package fr.pimsync.prototype

import org.junit.Assert.assertEquals
import org.junit.Test

class ShownNameTest {
    @Test
    fun `signs tell shared and protected apart`() {
        val open = CalendarDef("pimsync-calendar-a", "Famille", 0)
        val locked = open.copy(salt = "s", check = "c")
        assertEquals(listOf("Famille", "Famille 👥", "Famille 🔒", "Famille 👥 🔒"),
            listOf(open to false, open to true, locked to false, locked to true).map { (def, shared) -> PimSyncCalendar.shownName(def, shared) })
    }
}
