package fr.pimsync.prototype

import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationReadResult
import fr.pimsync.engine.OperationStore
import fr.pimsync.engine.PimSyncEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class BackupTest {
    private class MemoryStore : OperationStore {
        val operations = mutableListOf<Operation>()
        override fun readAll() = OperationReadResult(operations.toList())
        override fun append(operation: Operation) { operations += operation }
    }

    private val club = CalendarDef("pimsync-calendar-club", "Club ciné", CalendarDefs.DEFAULT_COLOR)
    private fun event(title: String) = EventPayload.wrap(club.objectId,
        PimEventSeries(PimEvent(uid = title, title = title, startMillis = 0, endMillis = 3_600_000)), null, 0L)

    private fun journal(store: MemoryStore = MemoryStore()) = PimSyncEngine(store, "tel-a").apply {
        upsert(club.objectId, CalendarDefs.encode(club))
        upsert("pimsync-event-1", event("Alien"))
        upsert("pimsync-event-2", event("Brazil"))
        upsert("pimsync-test-1", "BEGIN:VCARD\r\nFN:Zoé\r\nEND:VCARD\r\n")
    }

    private fun content(store: MemoryStore, keys: Map<String, String> = emptyMap()) = BackupContent("tel-a", 1234L, store.operations.toList(),
        mapOf("sync_period_minutes" to 60, "export_all_accounts" to false, "calendar_mode_x" to "HIDDEN"), keys, "vcf é".toByteArray(), "ics".toByteArray())

    private fun zip(content: BackupContent, password: String?) =
        ByteArrayOutputStream().also { BackupArchive.write(content, password?.toCharArray(), it) }.toByteArray()

    private fun payload(engine: PimSyncEngine, id: String) = (engine.inspect(id).state as ObjectState.Current).operation.payload!!
    private fun restore(engine: PimSyncEngine, saved: BackupContent, changed: Boolean, key: ByteArray? = null) =
        BackupRestore.plan(engine.inspectAll(), BackupArchive.engineOf(saved).inspectAll(), changed) { listOfNotNull(key) }.also { BackupRestore.apply(engine, it) }

    @Test
    fun archiveRoundTrip() {
        val store = MemoryStore().also { journal(it) }
        for (password in listOf(null, "motdepasse-é")) {
            val read = BackupArchive.read(zip(content(store, mapOf(club.objectId to "ab")), password).inputStream(), password?.toCharArray())
            assertEquals(store.operations, read.operations)
            assertEquals(60, read.settings["sync_period_minutes"])
            assertEquals(false, read.settings["export_all_accounts"])
            assertArrayEquals("vcf é".toByteArray(), read.contactsVcf)
            // Les clés des agendas privés ne sortent jamais dans une archive en clair.
            assertEquals(if (password == null) emptyMap<String, String>() else mapOf(club.objectId to "ab"), read.keys)
        }
    }

    @Test
    fun passwordIsRequiredAndChecked() {
        val bytes = zip(content(MemoryStore().also { journal(it) }), "motdepasse")
        assertFalse(assertThrows(BackupPasswordException::class.java) { BackupArchive.read(bytes.inputStream(), null) }.wrong)
        assertTrue(assertThrows(BackupPasswordException::class.java) { BackupArchive.read(bytes.inputStream(), "autre".toCharArray()) }.wrong)
        // Un texte long : deux lettres se trouvent par hasard dans des octets chiffrés.
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("BEGIN:VCARD"))
        System.getenv("PIMSYNC_TEST_ZIP")?.let { File(it).writeBytes(bytes) }
    }

    @Test
    fun otherFilesAreRefused() {
        assertThrows(IOException::class.java) { BackupArchive.read("pas un zip".byteInputStream(), null) }
        val bytes = zip(content(MemoryStore().also { journal(it) }), null)
        assertThrows(IOException::class.java) { BackupArchive.read(bytes.copyOf(bytes.size / 3).inputStream(), null) }
    }

    @Test
    fun emptyJournalIsRebuiltWithoutConflictWithAnOldDevice() {
        val old = MemoryStore().also { journal(it) }
        val fresh = MemoryStore()
        val engine = PimSyncEngine(fresh, "tel-b")
        assertEquals(4, restore(engine, content(old), changed = false).writes.size)
        assertEquals(0, restore(engine, content(old), changed = false).writes.size)
        // L'ancien appareil réapparaît avec les originaux : la restauration leur succède.
        fresh.operations += old.operations
        assertTrue(engine.inspectAll().all { it.state is ObjectState.Current })
    }

    @Test
    fun changesAreRevertedOnlyOnRequest() {
        val store = MemoryStore()
        val engine = journal(store)
        val saved = content(store)
        engine.upsert("pimsync-event-1", event("Aliens"))
        engine.delete("pimsync-event-2")
        engine.upsert("pimsync-event-3", event("Nouveau"))
        engine.upsert(club.objectId, CalendarDefs.encode(club.copy(name = "Ciné")))
        assertTrue(restore(engine, saved, changed = false).writes.isEmpty())
        assertEquals(2, restore(engine, saved, changed = true).writes.size)
        assertEquals(event("Alien"), payload(engine, "pimsync-event-1"))
        assertEquals(event("Brazil"), payload(engine, "pimsync-event-2"))
        assertEquals(event("Nouveau"), payload(engine, "pimsync-event-3"))
        assertEquals("Ciné", CalendarDefs.decode(club.objectId, payload(engine, club.objectId)).name)
    }

    @Test
    fun calendarMadePrivateSinceStaysPrivate() {
        val store = MemoryStore()
        val engine = journal(store)
        val saved = content(store)
        var key: ByteArray? = null
        CalendarProtection.protect(engine, club, "secret") { key = it }
        assertEquals(0, restore(engine, saved, changed = true, key = key).writes.size)
        engine.delete("pimsync-event-1")
        assertEquals(2, restore(engine, saved, changed = true, key = null).locked)
        assertEquals(1, restore(engine, saved, changed = true, key = key).writes.size)
        assertTrue(EventPayload.isEncrypted(payload(engine, "pimsync-event-1")))
        val keys = mapOf(club.objectId to CalendarCrypto.keyToText(key!!), "pimsync-calendar-autre" to "ab")
        assertEquals(setOf(club.objectId), BackupRestore.usableKeys(engine.inspectAll(), keys) { false }.keys)
        assertTrue(BackupRestore.usableKeys(engine.inspectAll(), keys) { true }.isEmpty())
        assertTrue(BackupRestore.usableKeys(engine.inspectAll(), mapOf(club.objectId to "ab".repeat(32))) { false }.isEmpty())
    }

    @Test
    fun encryptedBackupFollowsAPasswordRemovedSince() {
        val store = MemoryStore()
        val engine = journal(store)
        var key = ByteArray(0)
        CalendarProtection.protect(engine, club, "secret") { key = it }
        val saved = content(store)
        CalendarProtection.unprotect(engine, CalendarDefs.decode(club.objectId, payload(engine, club.objectId)), key)
        assertEquals(0, restore(engine, saved, changed = true, key = key).writes.size)
        engine.delete("pimsync-event-1")
        assertEquals(1, restore(engine, saved, changed = true, key = key).writes.size)
        assertEquals("Alien", EventPayload.unwrap(payload(engine, "pimsync-event-1")) { null }!!.master.title)
    }

    @Test
    fun otherAccountsKeepTheirNameInsideTheArchiveOnly() {
        val others = listOf(BackupOther("Google — a@example.invalid", BackupOther.Kind.CONTACTS, 1, "un".toByteArray()),
            BackupOther("WhatsApp", BackupOther.Kind.CONTACTS, 2, "deux".toByteArray()), BackupOther("Travail", BackupOther.Kind.CALENDAR, 3, "trois".toByteArray()))
        val bytes = zip(BackupContent("tel-a", 1L, emptyList(), emptyMap(), others = others), "motdepasse")
        assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("example.invalid"))
        val read = BackupArchive.read(bytes.inputStream(), "motdepasse".toCharArray())
        assertEquals(others.map { listOf(it.label, it.kind, it.count, String(it.bytes)) }, read.others.map { listOf(it.label, it.kind, it.count, String(it.bytes)) })
        assertTrue(read.contactsVcf == null && BackupArchive.engineOf(read).inspectAll().isEmpty())
    }

    @Test
    fun otherContactsAreCopiedOnlyOnce() {
        fun card(name: String, phones: List<String> = emptyList(), emails: List<String> = emptyList()) = PimContactCard(name, phones, emails)
        val known = listOf(card("Zoé Martin", listOf("06 12 34 56 78")))
        val found = BackupRestore.newContacts(known, listOf(
            card("zoé  martin", listOf("+33612345678")), // déjà dans PIMSync
            card("Zoé Martin", listOf("0700000000")), // homonyme : autre numéro
            card("Paul", listOf("0611111111")), card("Paul", listOf("+33 6 11 11 11 11")), // Google puis WhatsApp
            card("Paul"), card("Léa", emails = listOf("LEA@example.invalid"))))
        assertEquals(listOf("Zoé Martin", "Paul", "Léa"), found.map { it.displayName })
        assertEquals(emptyList<PimContactCard>(), BackupRestore.newContacts(known + found, found))
    }

    @Test
    fun eventsWithoutIdentifierStaySeparate() {
        fun series(title: String) = PimEventSeries(PimEvent(uid = "", title = title, startMillis = 0, endMillis = 3_600_000))
        val all = listOf("Dentiste", "Garage").map { BackupSources.withUid(series(it)) }
        assertEquals(2, ICalendarCodec.decode(ICalendarCodec.encodeCalendar(all, 0L)).size)
        assertEquals(all[0], BackupSources.withUid(series("Dentiste")))
    }

    @Test
    fun `the images of the contacts are in the archive`() {
        val image = byteArrayOf(1, 2, 3)
        val reference = ContactBlob.reference(image)
        val read = BackupArchive.read(zip(BackupContent("tel-a", 1L, emptyList(), emptyMap(), images = mapOf(reference to image)), "motdepasse").inputStream(), "motdepasse".toCharArray())
        assertEquals(listOf(reference), read.images.keys.toList())
        assertEquals(image.toList(), read.images.getValue(reference).toList())
    }
}
