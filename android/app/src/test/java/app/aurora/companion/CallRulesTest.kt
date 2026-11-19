package app.aurora.companion

import app.aurora.companion.CallRules.Caller
import app.aurora.companion.CallRules.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallRulesTest {
    private val friend = Caller("+91 98765 43210", inContacts = true, family = false)
    private val mum = Caller("09876501234", inContacts = true, family = true)
    private val stranger = Caller("8123456789", inContacts = false, family = false)

    @Test
    fun only_indian_mobile_numbers_are_texted() {
        assertEquals("+919876543210", CallRules.mobile("+91 98765-43210"))
        assertEquals("+919876543210", CallRules.mobile("09876543210"))
        assertEquals("+919876543210", CallRules.mobile("9876543210"))
        assertEquals("+919876543210", CallRules.mobile("919876543210"))
        assertNull(CallRules.mobile("04423456789"))          // a landline
        assertNull(CallRules.mobile("1401234567"))           // 140-series telemarketing
        assertNull(CallRules.mobile("+1 650 555 1234"))      // abroad
        assertNull(CallRules.mobile("+44 7911 123456"))
        assertNull(CallRules.mobile("AX-AIRTEL"))
        assertNull(CallRules.mobile("12345"))
        assertNull(CallRules.mobile(""))
        assertNull(CallRules.mobile(null))
    }

    @Test
    fun everyone_but_family_is_asked_what_the_call_is_about() {
        assertTrue(CallRules.decide(Kind.PURPOSE, friend, emptySet(), 0).send)
        assertTrue(CallRules.decide(Kind.PURPOSE, stranger, emptySet(), 0).send)
        val family = CallRules.decide(Kind.PURPOSE, mum, emptySet(), 0)
        assertFalse(family.send)
        assertEquals("family", family.why)
    }

    @Test
    fun only_contacts_get_the_missed_call_text() {
        assertTrue(CallRules.decide(Kind.MISSED, friend, emptySet(), 0).send)
        assertTrue(CallRules.decide(Kind.MISSED, mum, emptySet(), 0).send)
        assertFalse(CallRules.decide(Kind.MISSED, stranger, emptySet(), 0).send)
    }

    @Test
    fun once_a_day_per_number_and_a_daily_limit() {
        val sent = setOf(CallRules.key(Kind.PURPOSE, "+919876543210"))
        assertFalse(CallRules.decide(Kind.PURPOSE, friend, sent, 1).send)
        assertTrue(CallRules.decide(Kind.MISSED, friend, sent, 1).send)          // the other text still may go
        assertFalse(CallRules.decide(Kind.PURPOSE, stranger, emptySet(), CallRules.DAILY_LIMIT).send)
        assertFalse(CallRules.decide(Kind.PURPOSE, Caller(null, false, false), emptySet(), 0).send)
    }

    @Test
    fun every_text_says_it_is_from_aurora() {
        assertTrue(CallRules.text(null, Kind.PURPOSE).contains("AURORA"))
        assertTrue(CallRules.text(null, Kind.MISSED).contains("AURORA"))
        assertEquals("AURORA (automated): Call you later.", CallRules.text("Call you later.", Kind.MISSED))
        assertEquals("Aurora here: busy.", CallRules.text("Aurora here: busy.", Kind.MISSED))
        assertTrue(CallRules.PURPOSE_TEXT.length <= 160 && CallRules.MISSED_TEXT.length <= 160)   // one SMS each
    }

    @Test
    fun replies_count_only_from_numbers_asked_within_the_hour() {
        val asked = mapOf("+919876543210" to 1_000_000L)
        assertTrue(CallRules.isReply("09876543210", asked, 1_000_000L + 60_000))
        assertFalse(CallRules.isReply("09876543210", asked, 1_000_000L + CallRules.REPLY_WINDOW_MS + 1))
        assertFalse(CallRules.isReply("8123456789", asked, 1_000_100L))
        assertFalse(CallRules.isReply("AX-BANK", asked, 1_000_100L))
    }

    @Test
    fun replies_are_shown_flat_and_short() {
        assertEquals("About the parcel. Call back pls", CallRules.replyShown("About the parcel.\n\n Call back  pls "))
        val long = CallRules.replyShown("x".repeat(1000))
        assertEquals(CallRules.REPLY_SHOWN, long.length)
        assertTrue(long.endsWith("…"))
        assertEquals("+91 98765 43210", CallRules.shown("09876543210"))
        assertEquals("A hidden number", CallRules.shown(""))
    }
}
