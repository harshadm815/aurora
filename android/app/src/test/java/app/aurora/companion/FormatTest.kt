package app.aurora.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Format.needsPc: what waits for the PC when the phone can't do a message itself (offline plan C). */
class FormatTest {
    private fun pc(message: String) = assertTrue(message, Format.needsPc(message))
    private fun phone(message: String) = assertFalse(message, Format.needsPc(message))

    @Test
    fun forgetting_a_memory_waits_for_the_pc() {
        pc("forget my wifi password")
        pc("Forget that my locker code is 4512")
        pc("forget about my old address")
        pc("please forget what I said about Rahul")
        pc("delete the memory about my car")
        pc("erase my notes about work")
        pc("remove what I told you about my job")
        pc("Aurora, could you forget my sister's birthday?")
        // "Never mind" is talk, not a deletion.
        phone("forget it")
        phone("forget about it")
        phone("forget that")
        phone("oh forget it, never mind")
        phone("don't forget to drink water")
    }

    @Test
    fun the_pcs_devices_and_programs_wait_for_the_pc() {
        pc("turn off the geyser")
        pc("turn on the AC")
        pc("switch the heater on")
        pc("power off the TV")
        pc("turn on the light")
        pc("switch the bedroom fan off")
        pc("set volume to 30")
        pc("set the volume to 30")
        pc("turn down the PC's volume")
        pc("mute the TV")
        pc("close notepad")
        pc("close chrome")
        pc("play some music")
        pc("play despacito")
        pc("play some music on my computer")
        pc("pause the music")
        pc("next song")
        pc("shut down the PC")
        pc("restart my laptop")
    }

    @Test
    fun schedules_routines_and_the_camera_wait_for_the_pc() {
        pc("schedule a backup every day at 9")
        pc("every morning at 7 turn on the lights")
        pc("every day at 9 check my email")
        pc("remind me every day at 9 to take my pills")
        pc("run my morning routine")
        pc("show my scheduled tasks")
        pc("what do you see")
        pc("what can you see?")
        pc("look around")
        pc("take a look")
        pc("what's in front of you")
        pc("describe the room")
        pc("how do I look")
        pc("read this")
    }

    @Test
    fun files_email_screenshots_and_sensors_wait_for_the_pc() {
        pc("open the folder with my invoices")
        pc("find my tax files")
        pc("move the documents to the desktop")
        pc("check my email")
        pc("any new mail in my inbox")
        pc("take a screenshot")
        pc("what's the temperature in the room")
        pc("read the sensors")
        pc("what's on my webcam")
        pc("copy this to my PC")
    }

    @Test
    fun what_the_phone_does_itself_never_waits() {
        // Reminders, timers, to-dos, notes and memory, weather, news, Wikipedia, maths: done on the phone.
        phone("Remind me to call Mum at 6")
        phone("remind me in 20 minutes to stretch")
        phone("set a timer for 10 minutes")
        phone("add milk to my to-do list")
        phone("what's on my to-do list")
        phone("remember that my locker code is 4512")
        phone("take a note: buy stamps")
        phone("what are my memories about work")
        phone("what's my wifi password")
        phone("what's the weather in Pune?")
        phone("will it rain tomorrow")
        phone("latest news about cricket")
        phone("who is Ada Lovelace")
        phone("what's 15% of 240")
        phone("5 km in miles")
        // The phone's own tools.
        phone("open WhatsApp")
        phone("call Mum")
        phone("text Rahul: on my way")
        phone("turn on the torch")
        phone("turn off the flashlight")
        phone("turn on wifi")
        phone("switch bluetooth off")
        phone("turn on do not disturb")
        phone("put my phone on silent")
        phone("set the volume on my phone to 30")
        phone("mute my phone")
        phone("turn off the alarm")
        phone("how much battery")
        phone("how many steps today")
        // Things the model answers.
        phone("Explain photosynthesis simply")
        phone("Help me write a birthday message for my sister")
        phone("let's play a game")
        phone("play a game with me")
        phone("play 20 questions with me")
        phone("how do I turn off dark mode on android")
        phone("I go to the gym every day")
        phone("every day I feel tired")
        phone("my morning routine is boring, any tips")
        phone("close the door")
        phone("how do I look up a word in a dictionary")
        phone("read this book summary: the hobbit")
        phone("what is a desktop computer")
        phone("make a study schedule for my exams")
    }
}
