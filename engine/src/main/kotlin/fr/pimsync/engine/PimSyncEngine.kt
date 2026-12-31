package fr.pimsync.engine

import java.util.UUID

sealed interface ObjectState {
    data object Missing : ObjectState
    data class Current(val operation: Operation) : ObjectState
    data class Deleted(val tombstone: Operation) : ObjectState
    data class Conflict(val concurrentOperations: List<Operation>) : ObjectState
}

data class ObjectInspection(
    val objectId: String,
    val state: ObjectState,
    val invalidRecords: List<String>,
    val ignoredRecords: List<String>,
    /** Every known operation of this object, including the replaced ones. */
    val history: List<Operation> = emptyList()
) {
    /** The operation a device had at [version], including when several devices wrote the same thing (see [PimSyncEngine]). */
    fun at(version: VersionVector): Operation? = history.firstOrNull { it.version == version }
        ?: Ancestry.heads(history.filter { version.strictlyDominates(it.version) })
            .takeIf { heads -> heads.size > 1 && heads.distinctBy { it.kind to it.payload }.size == 1 && VersionVector.joinAll(heads.map { it.version }) == version }
            ?.first()
}

/** Reconstructs current state from immutable per-device events. No shared state file is written. */
class PimSyncEngine(
    private val store: OperationStore,
    private val deviceId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newOperationId: () -> String = { UUID.randomUUID().toString() }
) {
    init {
        require(deviceId.matches(Operation.DEVICE_ID_PATTERN)) { "Invalid device identifier: $deviceId" }
    }

    fun inspect(objectId: String): ObjectInspection {
        require(objectId.matches(Operation.OBJECT_ID_PATTERN)) { "Invalid object identifier: $objectId" }
        val read = store.readAll()
        val history = uniqueOperations(read.operations).filter { it.objectId == objectId }
        return ObjectInspection(objectId, resolve(history), read.invalidRecords, read.ignoredRecords, history)
    }

    fun inspectAll(): List<ObjectInspection> {
        val read = store.readAll()
        return uniqueOperations(read.operations).groupBy { it.objectId }.toSortedMap()
            .map { (objectId, history) ->
                ObjectInspection(
                    objectId = objectId,
                    state = resolve(history),
                    invalidRecords = read.invalidRecords,
                    ignoredRecords = read.ignoredRecords,
                    history = history
                )
            }
    }

    fun upsert(objectId: String, payload: String): Operation = appendNew(objectId, OperationKind.UPSERT, payload)

    fun delete(objectId: String): Operation = appendNew(objectId, OperationKind.DELETE, null)

    /** Appends an Android account edit from its last-synchronized causal version. */
    fun upsertFromBase(objectId: String, payload: String, baseVersion: VersionVector): Operation =
        appendNew(objectId, OperationKind.UPSERT, payload, baseVersion)

    fun deleteFromBase(objectId: String, baseVersion: VersionVector): Operation =
        appendNew(objectId, OperationKind.DELETE, null, baseVersion)

    private fun appendNew(
        objectId: String,
        kind: OperationKind,
        payload: String?,
        baseVersion: VersionVector? = null
    ): Operation {
        require(objectId.matches(Operation.OBJECT_ID_PATTERN)) { "Invalid object identifier: $objectId" }
        require(kind != OperationKind.UPSERT || payload != null) { "A demonstration edit needs text" }
        val read = store.readAll()
        check(read.invalidRecords.isEmpty()) {
            "Some journal files are incomplete or unreadable. Refresh after replication finishes before writing."
        }
        val history = uniqueOperations(read.operations).filter { it.objectId == objectId }
        var mergedVersion = (baseVersion ?: VersionVector.joinAll(history.map { it.version })).increment(deviceId)
        // This device wrote to the journal several times since [baseVersion]: with a counter lower than its own latest one,
        // the new edit would look already replaced and would silently disappear.
        if (history.any { it.version.strictlyDominates(mergedVersion) }) {
            val own = history.maxOf { it.version[deviceId] }
            mergedVersion = mergedVersion.join(VersionVector(mapOf(deviceId to own))).increment(deviceId)
        }
        val operation = Operation(
            schemaVersion = Operation.CURRENT_SCHEMA_VERSION,
            operationId = newOperationId(),
            deviceId = deviceId,
            objectId = objectId,
            kind = kind,
            version = mergedVersion,
            payload = payload,
            createdAtMillis = clock()
        )
        store.append(operation)
        return operation
    }

    private fun uniqueOperations(operations: List<Operation>): List<Operation> {
        val byId = linkedMapOf<String, Operation>()
        for (operation in operations) {
            val previous = byId.putIfAbsent(operation.operationId, operation)
            require(previous == null || previous == operation) {
                "Operation identifier ${operation.operationId} refers to different records"
            }
        }
        return byId.values.toList()
    }

    private fun resolve(history: List<Operation>): ObjectState {
        if (history.isEmpty()) return ObjectState.Missing
        // Several devices that wrote exactly the same thing do not disagree: one head stands for all of them, with their
        // joined version. It only depends on the journal, so every device gets the same result without writing anything.
        val heads = Ancestry.heads(history).groupBy { it.kind to it.payload }.values.map { same ->
            if (same.size == 1) same.single() else same.first().copy(version = VersionVector.joinAll(same.map { it.version }))
        }
        return when {
            heads.size > 1 -> ObjectState.Conflict(heads)
            heads.single().kind == OperationKind.DELETE -> ObjectState.Deleted(heads.single())
            else -> ObjectState.Current(heads.single())
        }
    }
}
