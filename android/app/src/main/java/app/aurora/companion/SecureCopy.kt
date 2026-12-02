package app.aurora.companion

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A read-only copy of your PC's secure memory, kept only while you allow it on the PC ("Keep a
 * read-only copy on my phone", switched on while the secure memory is unlocked). Sync.kt replaces it on
 * every pull and deletes it as soon as the PC says no; signing out (or the PC disconnecting this phone)
 * deletes it and its key (Aurora.forget).
 *
 * It's encrypted with an AES-256 key in the Android Keystore (the key never leaves the phone's secure
 * hardware, and it needs no fingerprint, so AURORA on the phone can read it to answer you). Each save gets
 * a new random IV, stored with the ciphertext. Anything that can't be read gives an empty list, never a
 * crash, and never a half-read copy. The Memory tab shows it only after your screen-lock check.
 */
object SecureCopy {
    private const val ALIAS = "aurora_secure_copy"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private const val FORMAT: Byte = 1                       // file layout: format, IV length, IV, ciphertext
    private const val MAX_ENTRIES = 500
    private const val MAX_TEXT = 4000
    private val lock = Any()
    /** How many times the copy was wiped (signed out): a save begun before a wipe writes nothing. */
    @Volatile private var wiped = 0

    private fun file(context: Context) = File(context.filesDir, "secure-copy.bin")

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun key(create: Boolean): SecretKey? {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))       // the Keystore picks a fresh random IV
        val sealed = cipher.doFinal(plain)
        val iv = cipher.iv
        return byteArrayOf(FORMAT, iv.size.toByte()) + iv + sealed
    }

    private fun decrypt(data: ByteArray): ByteArray? {
        if (data.size < 2 || data[0] != FORMAT) return null
        val ivSize = data[1].toInt() and 0xff
        if (ivSize < 12 || data.size < 2 + ivSize + TAG_BITS / 8) return null
        val key = key(create = false) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, data, 2, ivSize))
        return cipher.doFinal(data, 2 + ivSize, data.size - 2 - ivSize)  // fails if a single byte changed
    }

    /** The wipe count now: take it before fetching a copy, and give it to [save]. */
    fun wipes(): Int = wiped

    /**
     * Replaces the copy with [entries] from the PC ([{"id","text","updated"}]), fetched when the wipe
     * count was [since]. Nothing is written if the phone was signed out meanwhile (a wipe since, or no
     * longer paired): checked under the lock [wipe] holds, so a copy can never outlive a sign-out.
     */
    fun save(context: Context, entries: JSONArray, since: Int) {
        val kept = JSONArray()
        for (i in 0 until minOf(entries.length(), MAX_ENTRIES)) {
            val entry = entries.optJSONObject(i) ?: continue
            val text = entry.optString("text").take(MAX_TEXT)
            if (text.isBlank()) continue
            kept.put(JSONObject().put("id", entry.opt("id") ?: JSONObject.NULL).put("text", text)
                .put("updated", entry.opt("updated") ?: JSONObject.NULL))
        }
        val plain = JSONObject().put("entries", kept).put("at", System.currentTimeMillis()).toString()
            .toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            if (!SyncRules.mayKeepCopy(Aurora.get(context).paired, since, wiped)) return
            val sealed = try {
                encrypt(plain)
            } catch (error: Exception) {
                // A key the Keystore can't use any more: make a new one, once.
                Log.w("AURORA.secure", "Encrypting: ${error.javaClass.simpleName}")
                try {
                    keyStore().deleteEntry(ALIAS)
                    encrypt(plain)
                } catch (again: Exception) {
                    Log.w("AURORA.secure", "Encrypting again: ${again.javaClass.simpleName}")
                    null
                }
            }
            if (sealed == null) { clearLocked(context); return }     // never keep an old copy the PC replaced
            val target = file(context)
            val temp = File(target.path + ".tmp")
            try {
                temp.writeBytes(sealed)
                if (!temp.renameTo(target)) { temp.delete(); clearLocked(context) }
            } catch (error: Exception) {
                Log.w("AURORA.secure", "Saving: ${error.javaClass.simpleName}")
                temp.delete()
                clearLocked(context)
            }
        }
    }

    /** The texts of the copy; empty if there is none or it can't be read. */
    fun entries(context: Context): List<String> = synchronized(lock) {
        try {
            val f = file(context)
            if (!f.exists()) return@synchronized emptyList()
            val plain = decrypt(f.readBytes()) ?: return@synchronized emptyList()
            val items = JSONObject(String(plain, Charsets.UTF_8)).optJSONArray("entries") ?: JSONArray()
            (0 until items.length()).mapNotNull { items.optJSONObject(it)?.optString("text") }.filter { it.isNotBlank() }
        } catch (error: Exception) {
            Log.w("AURORA.secure", "Reading: ${error.javaClass.simpleName}")
            emptyList()
        }
    }

    /** Deletes the copy. */
    fun clear(context: Context) = synchronized(lock) { clearLocked(context) }

    /**
     * Deletes the copy and its Keystore key, so nothing on the phone can read it again (you signed out,
     * or the PC disconnected this phone). A later copy gets a new key.
     */
    fun wipe(context: Context) = synchronized(lock) {
        wiped++
        clearLocked(context)
        try {
            keyStore().deleteEntry(ALIAS)
        } catch (error: Exception) {
            Log.w("AURORA.secure", "Deleting the key: ${error.javaClass.simpleName}")
        }
    }

    private fun clearLocked(context: Context) {
        file(context).delete()
        File(file(context).path + ".tmp").delete()
    }

    /** True when there is a copy (it may still turn out unreadable: then entries() is empty). */
    fun present(context: Context): Boolean = file(context).exists()
}
