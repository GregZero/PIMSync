package fr.pimsync.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ICalendarCodecTest {
    private val paris = "Europe/Paris"

    @Test
    fun timedEventWithReminderAndRecurrenceRoundTrips() {
        val start = ICalendarCodec.parseDateValue("20261224T100000", paris)!!
        val series = PimEventSeries(
            PimEvent(
                uid = "abc", title = "Réunion; budget, 2027", location = "Salle\nB", description = "Ligne 1\\Ligne 2",
                startMillis = start, endMillis = start + 3_600_000, timeZone = paris, rrule = "FREQ=WEEKLY;BYDAY=TH",
                exdates = listOf(start + 7 * 86_400_000L), reminders = listOf(15, 0), free = true, status = "TENTATIVE"
            ),
            listOf(PimEvent(uid = "abc", title = "Déplacée", startMillis = start + 14 * 86_400_000L + 3_600_000,
                endMillis = start + 14 * 86_400_000L + 7_200_000, timeZone = paris, recurrenceId = start + 14 * 86_400_000L))
        )
        val text = ICalendarCodec.encode(series, 0L)
        assertTrue(text.contains("DTSTART;TZID=Europe/Paris:20261224T100000\r\n"))
        assertTrue(text.contains("SUMMARY:Réunion\\; budget\\, 2027\r\n"))
        assertTrue(text.contains("TRIGGER:-PT15M"))
        val back = ICalendarCodec.decodeOne(text)
        assertEquals(series.master.copy(reminders = listOf(0, 15)), back.master.copy(reminders = back.master.reminders.sorted()))
        assertEquals(1, back.exceptions.size)
        assertEquals(series.exceptions[0].recurrenceId, back.exceptions[0].recurrenceId)
        assertEquals("Déplacée", back.exceptions[0].title)
    }

    @Test
    fun allDayEventUsesDatesAndExclusiveEnd() {
        val text = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:x\r\nDTSTART;VALUE=DATE:20261225\r\nSUMMARY:Noël\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
        val e = ICalendarCodec.decode(text, paris).single().master
        assertTrue(e.allDay)
        assertEquals(ICalendarCodec.parseDateValue("20261225", "UTC"), e.startMillis)
        assertEquals(e.startMillis + 86_400_000L, e.endMillis)
        assertTrue(ICalendarCodec.encode(PimEventSeries(e), 0L).contains("DTEND;VALUE=DATE:20261226"))
    }

    @Test
    fun foldedLinesUtcTimesDurationAndAlarmsAreRead() {
        val text = """
            BEGIN:VCALENDAR
            BEGIN:VTIMEZONE
            TZID:Romance Standard Time
            END:VTIMEZONE
            BEGIN:VEVENT
            UID:y
            DTSTART:20261201T080000Z
            DURATION:PT1H30M
            DESCRIPTION:Une description qui a été
             pliée
            BEGIN:VALARM
            TRIGGER;RELATED=END:-PT30M
            ACTION:DISPLAY
            END:VALARM
            BEGIN:VALARM
            TRIGGER:-P1D
            END:VALARM
            END:VEVENT
            BEGIN:VEVENT
            UID:z
            DTSTART;TZID=Romance Standard Time:20261202T090000
            DTEND;TZID=Romance Standard Time:20261202T100000
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val all = ICalendarCodec.decode(text, paris)
        val y = all[0].master
        assertEquals("UTC", y.timeZone)
        assertEquals(90 * 60_000L, y.endMillis - y.startMillis)
        assertEquals("Une description qui a étépliée", y.description)
        // 30 min avant la fin = 1 h après le début : Android ne sait pas, le rappel est ramené au début.
        assertEquals(listOf(0, 1440), y.reminders.sorted())
        // Fuseau Windows inconnu : on retombe sur le fuseau par défaut.
        assertEquals(paris, all[1].master.timeZone)
        assertEquals(ICalendarCodec.parseDateValue("20261202T090000", paris), all[1].master.startMillis)
    }

    @Test
    fun longLinesAreFoldedAt75Octets() {
        val e = PimEvent(uid = "u", title = "é".repeat(100), startMillis = 0, endMillis = 0)
        val text = ICalendarCodec.encode(PimEventSeries(e), 0L)
        text.split("\r\n").forEach { assertTrue(it.toByteArray(Charsets.UTF_8).size <= 75) }
        assertEquals("é".repeat(100), ICalendarCodec.decodeOne(text).master.title)
    }

    @Test
    fun androidExdateFormatsAreParsed() {
        assertEquals(listOf(ICalendarCodec.parseDateValue("20261231T090000Z", "UTC")),
            PimSyncCalendar.parseAndroidDates("20261231T090000Z"))
        assertEquals(listOf(ICalendarCodec.parseDateValue("20261231T100000", paris)),
            PimSyncCalendar.parseAndroidDates("Europe/Paris;20261231T100000"))
        assertEquals(2, PimSyncCalendar.parseAndroidDates("20261231,20270101").size)
    }

    @Test
    fun durationsParse() {
        assertEquals(-15 * 60_000L, ICalendarCodec.duration("-PT15M"))
        assertEquals(7 * 86_400_000L + 3_600_000L, ICalendarCodec.duration("P1WT1H"))
        assertEquals(3_600_000L, ICalendarCodec.duration("P3600S".replace("P", "PT")))
    }
}
