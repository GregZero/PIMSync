package fr.pimsync.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarBookTest {
    private val series = PimEventSeries(PimEvent(uid = "u1", title = "Ciné", startMillis = 0, endMillis = 3_600_000))

    @Test
    fun plainPayloadCarriesItsCalendar() {
        val payload = EventPayload.wrap("pimsync-calendar-club", series, null, 0L)
        assertFalse(EventPayload.isEncrypted(payload))
        assertEquals("pimsync-calendar-club", EventPayload.calendarOf(payload))
        assertEquals("Ciné", EventPayload.unwrap(payload) { null }!!.master.title)
    }

    @Test
    fun oldPayloadsBelongToTheDefaultCalendar() {
        assertEquals(CalendarDefs.DEFAULT_ID, EventPayload.calendarOf(ICalendarCodec.encode(series, 0L)))
    }

    @Test
    fun privatePayloadNeedsTheRightPassword() {
        val salt = CalendarCrypto.newSalt()
        val key = CalendarCrypto.deriveKey("secret", salt)
        val check = CalendarCrypto.checkValue(key)
        val payload = EventPayload.wrap("pimsync-calendar-greg", series, key, 0L)
        assertTrue(EventPayload.isEncrypted(payload))
        assertFalse(payload.contains("Ciné"))
        assertEquals("pimsync-calendar-greg", EventPayload.calendarOf(payload))
        assertNull(EventPayload.unwrap(payload) { null })
        val wrong = CalendarCrypto.deriveKey("autre", salt)
        assertFalse(CalendarCrypto.matches(wrong, check))
        assertNull(EventPayload.unwrap(payload) { wrong })
        assertTrue(CalendarCrypto.matches(CalendarCrypto.deriveKey("secret", salt), check))
        assertEquals(series.master, EventPayload.unwrap(payload) { key }!!.master)
        assertEquals(key.toList(), CalendarCrypto.keyFromText(CalendarCrypto.keyToText(key)).toList())
    }

    @Test
    fun clearPayloadCanBeEncryptedLater() {
        val key = CalendarCrypto.deriveKey("secret", CalendarCrypto.newSalt())
        val clear = EventPayload.wrap("pimsync-calendar-club", series, null, 0L)
        val payload = EventPayload.encryptClear(clear, key)
        assertTrue(EventPayload.isEncrypted(payload))
        assertFalse(payload.contains("Ciné"))
        assertEquals("pimsync-calendar-club", EventPayload.calendarOf(payload))
        assertEquals(EventPayload.unwrap(clear) { null }, EventPayload.unwrap(payload) { key })
    }

    @Test
    fun birthdaysAreParsed() {
        assertEquals(BirthdayCalendar.Birthday(1980, 5, 17), BirthdayCalendar.parse("1980-05-17"))
        assertEquals(BirthdayCalendar.Birthday(null, 5, 17), BirthdayCalendar.parse("--05-17"))
        assertEquals(BirthdayCalendar.Birthday(1980, 5, 17), BirthdayCalendar.parse("19800517"))
        assertEquals(BirthdayCalendar.Birthday(null, 2, 29), BirthdayCalendar.parse("--0229"))
        assertEquals(BirthdayCalendar.Birthday(1980, 5, 17), BirthdayCalendar.parse("1980-05-17T00:00:00Z"))
        assertNull(BirthdayCalendar.parse("17/05/1980"))
        assertEquals(ICalendarCodec.parseDateValue("20000229", "UTC"), BirthdayCalendar.startMillis(BirthdayCalendar.Birthday(null, 2, 29)))
    }
}
