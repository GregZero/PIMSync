package fr.pimsync.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.concurrent.thread

class ReliabilityTest {
    private class Store : OperationStore {
        val operations = mutableListOf<Operation>()
        var reads = 0
        override fun readAll(): OperationReadResult { reads++; return OperationReadResult(operations.toList()) }
        override fun append(operation: Operation) { operations += operation }
    }

    @Test
    fun `a snapshot reads the journal once and sees its own writes`() {
        val store = Store()
        val engine = PimSyncEngine(SnapshotStore(store), "a")
        repeat(20) { engine.upsert("c-$it", "x") }
        engine.upsert("c-0", "y")
        assertEquals(1, store.reads)
        assertEquals(21, store.operations.size)
        assertEquals("y", (engine.inspect("c-0").state as ObjectState.Current).operation.payload)
        assertEquals(2, engine.inspect("c-0").history.size)
    }

    @Test
    fun `an edit from an old base is never lost behind this device's own later writes`() {
        val store = Store()
        val engine = PimSyncEngine(store, "a")
        val base = engine.upsert("c", "1").version
        engine.upsert("c", "2")
        engine.upsert("c", "3")
        engine.upsertFromBase("c", "edit", base)
        assertEquals("edit", (engine.inspect("c").state as ObjectState.Current).operation.payload)
    }

    @Test
    fun `an edit from an old base still conflicts with another device`() {
        val store = Store()
        val a = PimSyncEngine(store, "a")
        val base = a.upsert("c", "1").version
        PimSyncEngine(store, "b").upsert("c", "b")
        a.upsert("c", "2")
        a.upsertFromBase("c", "edit", base)
        val heads = (a.inspect("c").state as ObjectState.Conflict).concurrentOperations
        assertTrue(heads.any { it.payload == "edit" })
        assertTrue(heads.size == 2)
    }

    @Test
    fun `the common ancestor of a conflict is the last shared version`() {
        val store = Store()
        val a = PimSyncEngine(store, "a")
        val b = PimSyncEngine(store, "b")
        a.upsert("c", "1")
        val shared = b.upsert("c", "2").version
        a.upsertFromBase("c", "a", shared)
        b.upsertFromBase("c", "b", shared)
        val inspection = a.inspect("c")
        val heads = (inspection.state as ObjectState.Conflict).concurrentOperations
        assertEquals("2", Ancestry.common(heads, inspection.history)?.payload)
        assertEquals(listOf("2", "1"), Ancestry.of(heads[0], inspection.history).map { it.payload })
    }

    @Test
    fun `independent creations have no common ancestor`() {
        val store = Store()
        PimSyncEngine(store, "a").upsertFromBase("c", "a", VersionVector())
        PimSyncEngine(store, "b").upsertFromBase("c", "b", VersionVector())
        val inspection = PimSyncEngine(store, "a").inspect("c")
        assertNull(Ancestry.common((inspection.state as ObjectState.Conflict).concurrentOperations, inspection.history))
    }

    @Test
    fun `writers wait for each other`() {
        val store = Store()
        (1..8).map { thread { JournalLock.write { PimSyncEngine(store, "a").upsert("c", "$it") } } }.forEach { it.join() }
        assertEquals((1L..8L).toList(), store.operations.map { it.version["a"] })
    }

    @Test
    fun `the same content written on two devices is not a conflict`() {
        val store = Store()
        val a = PimSyncEngine(store, "a")
        val base = a.upsert("c", "1").version
        a.upsertFromBase("c", "same", base)
        PimSyncEngine(store, "b").upsertFromBase("c", "same", base)
        val state = a.inspect("c").state as ObjectState.Current
        assertEquals("same", state.operation.payload)
        assertTrue(store.operations.all { it.version == state.operation.version || state.operation.version.strictlyDominates(it.version) })
        assertEquals("same", a.inspect("c").at(state.operation.version)?.payload)
        // Une suppression face à une modification reste un conflit.
        a.deleteFromBase("d", a.upsert("d", "1").version)
        PimSyncEngine(store, "b").upsertFromBase("d", "2", VersionVector())
        assertTrue(a.inspect("d").state is ObjectState.Conflict)
    }
}
