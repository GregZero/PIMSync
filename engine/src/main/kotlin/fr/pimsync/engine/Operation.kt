package fr.pimsync.engine

enum class OperationKind {
    UPSERT,
    DELETE
}

/**
 * [signer]: public key of the writer. [sources]: identifiers of the operations of the private journal this one was
 * published from, so that another device of the same person knows whether it has caught up.
 */
data class OperationProof(val signer: String, val signature: String, val sources: List<String> = emptyList())

/** One immutable journal event. Payload is demonstration text for now; it contains no Android PIM data. */
data class Operation(
    val schemaVersion: Int,
    val operationId: String,
    val deviceId: String,
    val objectId: String,
    val kind: OperationKind,
    val version: VersionVector,
    val payload: String?,
    val createdAtMillis: Long,
    /** Only in the folder shared with other people: who wrote this operation, checked before the engine sees it. */
    val proof: OperationProof? = null
) {
    init {
        require(schemaVersion == CURRENT_SCHEMA_VERSION) { "Unsupported operation schema: $schemaVersion" }
        require(operationId.isNotBlank()) { "Operation identifier cannot be blank" }
        require(deviceId.matches(DEVICE_ID_PATTERN)) { "Invalid device identifier: $deviceId" }
        require(objectId.matches(OBJECT_ID_PATTERN)) { "Invalid object identifier: $objectId" }
        require(version[deviceId] > 0L) { "The operation version must include its writer device" }
        require(createdAtMillis >= 0L) { "Creation time cannot be negative" }
        when (kind) {
            OperationKind.UPSERT -> require(payload != null) { "UPSERT operations need a payload" }
            OperationKind.DELETE -> require(payload == null) { "DELETE operations cannot contain a payload" }
        }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        val DEVICE_ID_PATTERN = Regex("[A-Za-z0-9_-]{1,48}")
        val OBJECT_ID_PATTERN = Regex("[A-Za-z0-9._-]{1,128}")
    }
}
