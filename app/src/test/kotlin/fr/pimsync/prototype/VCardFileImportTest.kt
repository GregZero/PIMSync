package fr.pimsync.prototype

import org.junit.Assert.assertEquals
import org.junit.Test

class VCardFileImportTest {
    @Test
    fun `a file with several cards gives one contact per card`() {
        val file = """
            BEGIN:VCARD
            VERSION:3.0
            FN:Alice Exemple
            N:Exemple;Alice;;;
            TEL;TYPE=CELL:+33 6 00 00 00 01
            END:VCARD
            BEGIN:VCARD
            VERSION:3.0
            FN:Bruno Test
            EMAIL;TYPE=WORK:bruno@example.invalid
            END:VCARD
        """.trimIndent()

        val cards = VCardFileImport.parse(file)

        assertEquals(listOf("Alice Exemple", "Bruno Test"), cards.map { it.displayName })
        assertEquals("mobile", cards[0].typedPhones.single().type)
        assertEquals("work", cards[1].typedEmails.single().type)
    }

    @Test
    fun `vCard 2_1 quoted printable and bare types are understood`() {
        val file = "BEGIN:VCARD\r\nVERSION:2.1\r\n" +
            "N;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:Lef=C3=A8vre;H=C3=A9l=C3=A8ne;;;\r\n" +
            "FN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:H=C3=A9l=C3=A8ne Lef=\r\n=C3=A8vre\r\n" +
            "TEL;CELL;PREF:0600000002\r\nTEL;HOME:0100000003\r\nEND:VCARD\r\n"

        val card = VCardFileImport.parse(file).single()

        assertEquals("Hélène Lefèvre", card.displayName)
        assertEquals("Lefèvre", card.name.family)
        assertEquals("Hélène", card.name.given)
        assertEquals(listOf("mobile", "home"), card.typedPhones.map { it.type })
    }

    @Test
    fun `a card without FN gets a name from its other fields`() {
        val file = "BEGIN:VCARD\nVERSION:3.0\nTEL:0600000004\nEND:VCARD\n"

        assertEquals("0600000004", VCardFileImport.parse(file).single().displayName)
    }

    @Test
    fun `text outside cards and empty cards are ignored`() {
        val file = "bonjour\nBEGIN:VCARD\nVERSION:3.0\nEND:VCARD\n"

        assertEquals(0, VCardFileImport.parse(file).size)
    }
}
