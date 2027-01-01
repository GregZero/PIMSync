package fr.pimsync.prototype

import org.junit.Assert.assertEquals
import org.junit.Test

class MoveEventsTest {
    private val now = 1_800_000_000_000L
    private val day = 24L * 60L * 60L * 1000L
    private fun event(title: String, days: Int, allDay: Boolean = false, recurring: Boolean = false, last: Long? = null) =
        PimSyncCalendar.EventRow(title.hashCode().toLong(), title, now + days * day - 1000L, allDay, recurring, last)

    @Test
    fun `next events first, then running series, then the past`() {
        val events = listOf(event("ancien", -30), event("série finie", -60, recurring = true, last = now - day), event("dans un mois", 30), event("yoga", -300, recurring = true),
            event("hier", -1), event("demain", 1), event("aujourd’hui", 0, allDay = true), event("bridge", -200, recurring = true, last = now + day))
        assertEquals(listOf("aujourd’hui", "demain", "dans un mois", "bridge", "yoga", "hier", "ancien", "série finie"), PimSyncCalendar.sortForMove(events, now).map { it.title })
    }
}
