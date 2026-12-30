package fr.pimsync.prototype

import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationReadResult
import fr.pimsync.engine.OperationStore
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.VersionVector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarProtectionTest {
    private class MemoryStore(var failAfter: Int = Int.MAX_VALUE) : OperationStore {
        val operations = mutableListOf<Operation>()
        override fun readAll() = OperationReadResult(operations.toList())
        override fun append(operation: Operation) {
            check(operations.size < failAfter) { "écriture impossible" }
            operations += operation
        }
    }

    private val club = CalendarDef("pimsync-calendar-club", "Club ciné", CalendarDefs.DEFAULT_COLOR)
    private fun event(title: String, calendar: String) = EventPayload.wrap(
        calendar, PimEventSeries(PimEvent(uid = title, title = title, startMillis = 0, endMillis = 3_600_000)), null, 0L)

    private fun prepare(store: MemoryStore) = PimSyncEngine(store, "tel-a").apply {
        upsert(club.objectId, CalendarDefs.encode(club))
        upsert("pimsync-event-1", event("Alien", club.objectId))
        upsert("pimsync-event-2", event("Brazil", club.objectId))
        upsert("pimsync-event-3", event("Dentiste", CalendarDefs.DEFAULT_ID))
    }

    private fun payload(engine: PimSyncEngine, id: String) = (engine.inspect(id).state as ObjectState.Current).operation.payload!!

    @Test
    fun existingCalendarBecomesPrivate() {
        val engine = prepare(MemoryStore())
        var saved: ByteArray? = null
        assertEquals(2, CalendarProtection.protect(engine, club, "secret") { saved = it })
        val def = CalendarDefs.decode(club.objectId, payload(engine, club.objectId))
        assertTrue(def.isPrivate)
        assertEquals("Club ciné", def.name)
        assertTrue(CalendarCrypto.matches(CalendarCrypto.deriveKey("secret", def.salt), def.check))
        val encrypted = payload(engine, "pimsync-event-1")
        assertNull(EventPayload.unwrap(encrypted) { null })
        assertEquals("Alien", EventPayload.unwrap(encrypted) { saved }!!.master.title)
        assertFalse(EventPayload.isEncrypted(payload(engine, "pimsync-event-3")))
    }

    @Test
    fun conflictStopsBeforeAnyWrite() {
        val store = MemoryStore()
        val engine = prepare(store)
        PimSyncEngine(store, "tel-b").upsertFromBase("pimsync-event-1", event("Aliens", club.objectId), VersionVector())
        val before = store.operations.size
        assertThrows(IllegalStateException::class.java) { CalendarProtection.protect(engine, club, "secret") { error("clé enregistrée") } }
        assertEquals(before, store.operations.size)
    }

    @Test
    fun interruptedEncryptionCanBeFinished() {
        val store = MemoryStore()
        val engine = prepare(store)
        store.failAfter = store.operations.size + 2
        var saved: ByteArray? = null
        assertThrows(IllegalStateException::class.java) { CalendarProtection.protect(engine, club, "secret") { saved = it } }
        store.failAfter = Int.MAX_VALUE
        assertEquals(1, CalendarProtection.clearEvents(engine.inspectAll(), club.objectId).size)
        assertEquals(1, CalendarProtection.encryptEvents(engine, club.objectId, saved!!))
        assertTrue(CalendarProtection.clearEvents(engine.inspectAll(), club.objectId).isEmpty())
    }

    @Test
    fun passwordCanBeRemovedThenReplaced() {
        val engine = prepare(MemoryStore())
        val before = payload(engine, "pimsync-event-1")
        var old = ByteArray(0)
        CalendarProtection.protect(engine, club, "secret") { old = it }
        val secured = CalendarDefs.decode(club.objectId, payload(engine, club.objectId))
        assertEquals(CalendarProtection.Removal(2, 0), CalendarProtection.unprotect(engine, secured, old))
        assertEquals(club, CalendarDefs.decode(club.objectId, payload(engine, club.objectId)))
        assertEquals(before, payload(engine, "pimsync-event-1"))

        var new = ByteArray(0)
        assertEquals(2, CalendarProtection.protect(engine, club, "autre") { new = it })
        val again = CalendarDefs.decode(club.objectId, payload(engine, club.objectId))
        assertFalse(CalendarCrypto.matches(old, again.check))
        assertTrue(CalendarCrypto.matches(new, again.check))
    }

    @Test
    fun interruptedRemovalStaysPrivateAndCanBeRestarted() {
        val store = MemoryStore()
        val engine = prepare(store)
        var key = ByteArray(0)
        CalendarProtection.protect(engine, club, "secret") { key = it }
        val secured = CalendarDefs.decode(club.objectId, payload(engine, club.objectId))
        store.failAfter = store.operations.size + 1
        assertThrows(IllegalStateException::class.java) { CalendarProtection.unprotect(engine, secured, key) }
        assertTrue(CalendarDefs.decode(club.objectId, payload(engine, club.objectId)).isPrivate)
        store.failAfter = Int.MAX_VALUE
        assertEquals(CalendarProtection.Removal(1, 0), CalendarProtection.unprotect(engine, secured, key))
        assertTrue(CalendarProtection.encryptedEvents(engine.inspectAll(), club.objectId).isEmpty())
    }

    @Test
    fun lateEncryptedEventBlocksANewPasswordUntilRemovalIsFinished() {
        val engine = prepare(MemoryStore())
        var key = ByteArray(0)
        CalendarProtection.protect(engine, club, "secret") { key = it }
        CalendarProtection.unprotect(engine, CalendarDefs.decode(club.objectId, payload(engine, club.objectId)), key)
        engine.upsert("pimsync-event-4", EventPayload.encryptClear(event("Tardif", club.objectId), key))
        assertThrows(IllegalStateException::class.java) { CalendarProtection.protect(engine, club, "autre") { error("clé enregistrée") } }
        assertEquals(CalendarProtection.Removal(0, 1), CalendarProtection.unprotect(engine, club, ByteArray(32)))
        assertEquals(CalendarProtection.Removal(1, 0), CalendarProtection.unprotect(engine, club, key))
        assertEquals("Tardif", EventPayload.unwrap(payload(engine, "pimsync-event-4")) { null }!!.master.title)
    }
}
