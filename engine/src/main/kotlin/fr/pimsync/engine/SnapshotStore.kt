package fr.pimsync.engine

/**
 * Reads the journal once and serves every later read from memory, adding the operations written through it.
 * Meant for one synchronisation or one screen action: files replicated meanwhile are seen by the next one.
 */
class SnapshotStore(private val store: OperationStore) : OperationStore {
    private var snapshot: OperationReadResult? = null

    override fun readAll(): OperationReadResult = snapshot ?: store.readAll().also { snapshot = it }

    override fun append(operation: Operation) {
        val before = readAll()
        store.append(operation)
        snapshot = before.copy(operations = before.operations + operation)
    }
}
