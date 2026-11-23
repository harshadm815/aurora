package app.aurora.companion

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Look: a photo you take (or choose) is read for text and what's in it.
 *  - With your PC reachable it goes to AURORA there (/api/vision): objects, text, and (if you allow it in
 *    the PC's Settings → Emotions) the expression of a face. The PC looks at it and doesn't keep it.
 *  - Without the PC, Google's on-device text reader (ML Kit, inside this app) reads the text, Latin and
 *    Devanagari scripts, offline: the photo never leaves the phone.
 * The photo itself is kept only until the next one (one file in the app's private cache).
 */
object Vision {
    const val MAX_SIDE = 1600

    class Result(val description: String, val text: List<String>, val expression: String, val offline: Boolean)

    fun photoFile(context: Context): File = File(context.cacheDir, "look").apply { mkdirs() }.let { File(it, "photo.jpg") }

    /** A JPEG of at most MAX_SIDE pixels, upright (the camera's rotation applied). */
    fun prepare(open: () -> InputStream): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) throw IOException("That isn't a picture the phone can open.")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        var bitmap = open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: throw IOException("That isn't a picture the phone can open.")
        val degrees = try {
            open().use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        } catch (error: Exception) { 0f }
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
        if (degrees != 0f || scale < 1f) {
            val matrix = Matrix().apply { postScale(scale, scale); postRotate(degrees) }
            bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }
        if (bitmap.hasAlpha()) {                 // transparent (PNG): on white, so dark text stays readable
            val flat = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(flat).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
            bitmap = flat
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    /** On the PC if it can, otherwise offline on the phone (text only). [selfie]: you said it's you, so (if the
     *  PC's Settings allow) your expression is read. Blocking: not on the screen's thread. */
    fun look(context: Context, jpeg: ByteArray, selfie: Boolean = false): Result {
        val aurora = Aurora.get(context)
        var why = ""
        try {
            if (aurora.paired) {
                val reply = aurora.look(jpeg, selfie)
                if (reply.ok) {
                    val lines = reply.json.optJSONArray("text")
                    return Result(reply.json.optString("description"),
                        (0 until (lines?.length() ?: 0)).map { lines!!.getString(it) },
                        reply.json.optString("expression"), offline = false)
                }
                if (reply.status == 422) throw IOException(reply.error)     // not a picture: the phone can't help
                why = "the PC couldn't look at it (${reply.error.take(80)})"
            }
        } catch (error: IOException) {
            if (error.message?.contains("picture") == true) throw error
            why = if (error is NotConnected) "" else "the PC couldn't be reached"
        } catch (error: Exception) {
            why = "the PC couldn't look at it"
        }
        return Result(why, readHere(jpeg), "", offline = true)
    }

    /** ML Kit, offline: Latin and Devanagari text, best result first. */
    fun readHere(jpeg: ByteArray): List<String> {
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return emptyList()
        val image = InputImage.fromBitmap(bitmap, 0)
        val lines = mutableListOf<String>()
        for (options in listOf(TextRecognizerOptions.DEFAULT_OPTIONS, DevanagariTextRecognizerOptions.Builder().build())) {
            val recognizer = TextRecognition.getClient(options)
            try {
                val text = Tasks.await(recognizer.process(image))
                val found = text.textBlocks.flatMap { block -> block.lines.map { it.text.trim() } }.filter { it.isNotEmpty() }
                if (found.size > lines.size) { lines.clear(); lines += found }
            } catch (error: Exception) {
                // that script's reader isn't available: the other one may be
            } finally {
                recognizer.close()
            }
        }
        return lines
    }
}

/**
 * Hands the camera app one file to save the photo into (content://app.aurora.companion.look/photo.jpg),
 * with permission granted only for that request. Nothing else is reachable through it.
 */
class PhotoProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (uri.lastPathSegment != "photo.jpg") throw java.io.FileNotFoundException()
        val file = Vision.photoFile(context!!)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
