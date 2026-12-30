package fr.pimsync.prototype

import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationReadResult
import fr.pimsync.engine.OperationStore
import fr.pimsync.engine.PimSyncEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPayloadTest {
    private val journal = object : OperationStore {
        val operations = mutableListOf<Operation>()
        override fun readAll() = OperationReadResult(operations.toList())
        override fun append(operation: Operation) { operations += operation }
    }
    private val a = PimSyncEngine(journal, "a")
    private val b = PimSyncEngine(journal, "b")
    private val address = PimPostalAddress("home", "", "", "", "1 rue de l’Église", "Metz", "", "57000", "France")
    private val fax = PimLabeledValue("0102030405", androidType = 4)
    private val nickname = PimExtraRow("vnd.android.cursor.item/nickname", mapOf(1 to "Zou; le, \\grand", 2 to "1"))

    private fun card(vararg phones: PimLabeledValue, addresses: List<PimPostalAddress> = emptyList(), photo: String = "", extras: List<PimExtraRow> = emptyList()) =
        PimContactCard("Zoé", phones.map { it.value }, emptyList(), PimStructuredName(given = "Zoé"), phones.toList(), addresses = addresses, photo = photo, extras = extras)

    /** Ce qu'écrivait une version antérieure : ni marque, ni photo, ni champs supplémentaires, adresses décalées. */
    private fun old(card: PimContactCard): String {
        fun plain(values: List<PimLabeledValue>) = values.map { it.copy(androidType = null) }
        val shifted = card.addresses.map { it.copy(poBox = it.street, extended = it.poBox, street = it.extended, label = "") }
        return VCardCodec.encode(card.copy(photo = "", extras = emptyList(), typedPhones = plain(card.typedPhones), addresses = shifted))
            .replace("X-PIMSYNC-FORMAT:2\r\n", "")
    }

    private fun read(operation: Operation) = ContactPayload.read(operation, journal.operations)

    @Test
    fun `the new format keeps the photo, precise types, labels and extra rows`() {
        val card = card(fax, addresses = listOf(address.copy(type = "custom", label = "Chez \"Mamie\"")), photo = "QUJD".repeat(60), extras = listOf(nickname))
        val text = VCardCodec.encode(card)
        assertEquals(card, VCardCodec.decode(text))
        assertFalse(VCardCodec.isLegacy(text))
        assertTrue(text.lines().all { it.length <= 75 || !it.startsWith(" ") })
    }

    @Test
    fun `a card without a name stays without a name`() {
        val card = PimContactCard("", emptyList(), emptyList(), organization = "Mairie")
        assertTrue(VCardCodec.encode(card).contains("FN:Mairie"))
        assertEquals("", VCardCodec.decode(VCardCodec.encode(card)).displayName)
    }

    @Test
    fun `an unknown extra row type is refused`() {
        val text = VCardCodec.encode(card()).replace("END:VCARD", "X-PIMSYNC-DATA:vnd.android.cursor.item/group_membership;1\r\nEND:VCARD")
        assertTrue(VCardCodec.decode(text).extras.isEmpty())
    }

    @Test
    fun `photos of other vCard versions are read and web links are ignored`() {
        fun photo(line: String) = VCardFileImport.parse("BEGIN:VCARD\nVERSION:2.1\nFN:A\n$line\n\nEND:VCARD").single().photo
        assertEquals("QUJDREVG", photo("PHOTO;ENCODING=BASE64;JPEG:QUJD\n REVG"))
        assertEquals("QUJD", photo("PHOTO:data:image/jpeg;base64,QUJD"))
        assertEquals("", photo("PHOTO;VALUE=uri:https://example.org/a.jpg"))
    }

    @Test
    fun `an address written by an older version is put back in place`() {
        val full = address.copy(poBox = "BP 12", extended = "Quartier Sud")
        assertEquals(listOf(full), read(a.upsert("c", old(card(addresses = listOf(full))))).addresses)
    }

    @Test
    fun `an address shifted by several older phones is put back in place`() {
        a.upsert("c", old(card(addresses = listOf(address))))
        // Le second téléphone affichait la rue comme boîte postale, puis l'a décalée une seconde fois.
        val second = b.upsert("c", old(card(addresses = listOf(address.copy(street = "", poBox = address.street)))))
        assertEquals(listOf(address), read(second).addresses)
    }

    @Test
    fun `an edit from an older phone does not erase the photo`() {
        a.upsert("c", VCardCodec.encode(card(fax, photo = "QUJD", extras = listOf(nickname), addresses = listOf(address))))
        val edited = read(b.upsert("c", old(card(fax, PimLabeledValue("06", "mobile"), addresses = listOf(address)))))
        assertEquals("QUJD", edited.photo)
        assertEquals(listOf(nickname), edited.extras)
        assertEquals(listOf(fax, PimLabeledValue("06", "mobile")), edited.typedPhones)
        assertEquals(listOf(address), edited.addresses)
    }

    @Test
    fun `a photo removed by an up to date phone stays removed`() {
        a.upsert("c", VCardCodec.encode(card(photo = "QUJD")))
        a.upsert("c", VCardCodec.encode(card()))
        assertEquals("", read(b.upsert("c", old(card()))).photo)
    }

    @Test
    fun `local addresses are repaired only when they carry the shift`() {
        val operation = a.upsert("c", old(card(addresses = listOf(address))))
        fun repaired(shown: PimPostalAddress) = ContactPayload.repairLocal(card(addresses = listOf(shown)), operation, read(operation)).addresses.single()
        assertEquals(address, repaired(address.copy(street = "", poBox = address.street)))
        assertEquals(address, repaired(address))
        val edited = address.copy(street = "2 rue Neuve")
        assertEquals(edited, repaired(edited))
    }

    @Test
    fun `only what the journal lacks counts as more`() {
        assertTrue(ContactPayload.hasMore(card(photo = "QUJD"), card()))
        assertTrue(ContactPayload.hasMore(card(fax), card(fax.copy(androidType = null))))
        assertFalse(ContactPayload.hasMore(card(PimLabeledValue("06", "mobile")), card()))
        assertFalse(ContactPayload.hasMore(card(), card(photo = "QUJD")))
    }

    @Test
    fun `order does not make two cards different`() {
        val x = PimLabeledValue("1", "home"); val y = PimLabeledValue("2", "work")
        assertTrue(ContactPayload.same(card(x, y), card(y, x)))
        assertFalse(ContactPayload.same(card(x, y), card(x)))
    }

    @Test
    fun `merging proposes the only change and can keep every number`() {
        val home = PimLabeledValue("01 02", "home"); val mobile = PimLabeledValue("0102", "mobile"); val work = PimLabeledValue("03", "work")
        val base = card(home)
        val versions = listOf(card(home, work), card(home).copy(jobTitle = "Maire"))
        assertEquals(listOf("Téléphones", "Fonction"), ContactMerge.differing(versions))
        val choices = ContactMerge.differing(versions).associateWith { ContactMerge.suggest(it, versions, base) }
        val merged = ContactMerge.build(versions, choices)
        assertEquals(listOf(home, work), merged.typedPhones)
        assertEquals("Maire", merged.jobTitle)
        val all = ContactMerge.build(listOf(card(home), card(mobile, work)), mapOf("Téléphones" to ContactMerge.ALL))
        assertEquals(listOf(home, work), all.typedPhones)
        assertEquals(ContactMerge.ALL, ContactMerge.suggest("Téléphones", versions, null))
    }
}
