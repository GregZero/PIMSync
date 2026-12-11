package fr.pimsync.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactExportTest {
    private val day = 24L * 60L * 60L * 1000L

    @Test
    fun disabledExportIsNeverDue() {
        assertFalse(ContactExport.isDue(0, 0L, 10 * day))
    }

    @Test
    fun firstExportIsDueImmediately() {
        assertTrue(ContactExport.isDue(7, 0L, 10 * day))
    }

    @Test
    fun exportWaitsForThePeriod() {
        assertFalse(ContactExport.isDue(7, 10 * day, 16 * day))
        assertTrue(ContactExport.isDue(7, 10 * day, 17 * day))
        assertTrue(ContactExport.isDue(1, 10 * day, 11 * day))
    }

    @Test
    fun clockMovedBackStillExports() {
        assertTrue(ContactExport.isDue(1, 20 * day, 10 * day))
    }

    @Test
    fun exportedFileReadsBackAsTheSameCards() {
        val cards = listOf(
            PimContactCard(displayName = "Alice Test", phones = listOf("0600000000"), emails = emptyList()),
            PimContactCard(displayName = "Bob Test", phones = emptyList(), emails = listOf("bob@example.invalid"))
        )
        val file = ContactExport.join(cards.map(VCardCodec::encode))
        assertEquals(listOf("Alice Test", "Bob Test"), VCardFileImport.parse(file).map { it.displayName })
    }

    @Test
    fun onePersonIsExportedOnceWithThePreferredAccount() {
        val rows = listOf(
            ContactExport.RawRow(1, contactId = 10, accountType = "com.whatsapp"),
            ContactExport.RawRow(2, contactId = 10, accountType = "com.google"),
            ContactExport.RawRow(3, contactId = 20, accountType = "com.whatsapp"),
            ContactExport.RawRow(4, contactId = 30, accountType = "com.google"),
            ContactExport.RawRow(5, contactId = 30, accountType = PimSyncAccount.ACCOUNT_TYPE)
        )
        assertEquals(listOf(2L, 3L, 5L), ContactExport.onePerContact(rows))
    }
}
