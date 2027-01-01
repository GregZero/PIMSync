package fr.pimsync.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAccountsTest {
    @Test
    fun `les applications connues sont reconnues et nommees`() {
        assertEquals("Telegram", AppAccounts.nameOf("org.telegram.messenger"))
        assertEquals("Signal", AppAccounts.nameOf("org.thoughtcrime.securesms"))
        assertEquals("WhatsApp Business", AppAccounts.nameOf("com.whatsapp.w4b"))
        assertEquals("WhatsApp", AppAccounts.nameOf("com.whatsapp"))
        assertTrue(AppAccounts.isApp("com.whatsapp"))
    }

    @Test
    fun `une application inconnue se reconnait a ses propres lignes`() {
        assertTrue(AppAccounts.isApp("com.exemple.chat", listOf("vnd.android.cursor.item/vnd.com.exemple.chat.profile")))
        assertFalse(AppAccounts.isApp("com.exemple.chat", listOf("vnd.android.cursor.item/vnd.com.autre.profile")))
        assertFalse(AppAccounts.isApp("com.exemple.chat"))
    }

    @Test
    fun `telephone SIM Google et carnets d'adresses restent visibles`() {
        val google = listOf("vnd.android.cursor.item/vnd.com.google.cursor.item/contact_misc")
        for (type in listOf(null, "com.google", "com.android.sim", "vnd.sec.contact.phone", "bitfire.at.davdroid.address_book"))
            assertFalse("$type", AppAccounts.isApp(type, google))
        assertEquals("Google — a@example.invalid", ContactImportUi.SourceAccount("a@example.invalid", "com.google", emptyList()).label)
        assertEquals("Carte SIM (SIM1)", ContactImportUi.SourceAccount("SIM1", "com.android.sim", emptyList()).label)
    }
}
