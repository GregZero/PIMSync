package fr.pimsync.prototype

import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationKind
import fr.pimsync.engine.OperationProof
import fr.pimsync.engine.VersionVector
import org.json.JSONArray
import org.json.JSONObject

/** Forme JSON d'une opération, commune aux fichiers du journal et à la sauvegarde. */
object OperationJson {
    const val FORMAT = "pimsync-operation-v1"

    fun decode(json: JSONObject): Operation {
        val vectorJson = json.getJSONObject("version")
        val counters = vectorJson.keys().asSequence().associateWith { vectorJson.getLong(it) }
        val payload = if (json.isNull("payload")) null else json.getString("payload")
        return Operation(
            schemaVersion = json.getInt("schemaVersion"),
            operationId = json.getString("operationId"),
            deviceId = json.getString("deviceId"),
            objectId = json.getString("objectId"),
            kind = OperationKind.valueOf(json.getString("kind")),
            version = VersionVector(counters),
            payload = payload,
            createdAtMillis = json.getLong("createdAtMillis"),
            proof = json.optJSONObject("proof")?.let { proof ->
                val sources = proof.optJSONArray("sources")
                OperationProof(proof.getString("signer"), proof.getString("signature"), (0 until (sources?.length() ?: 0)).map { sources!!.getString(it) })
            }
        )
    }

    fun encode(operation: Operation) = JSONObject().apply {
        put("format", FORMAT)
        put("schemaVersion", operation.schemaVersion)
        put("operationId", operation.operationId)
        put("deviceId", operation.deviceId)
        put("objectId", operation.objectId)
        put("kind", operation.kind.name)
        put("version", JSONObject().apply {
            operation.version.counters.forEach { (deviceId, counter) -> put(deviceId, counter) }
        })
        put("payload", operation.payload ?: JSONObject.NULL)
        put("createdAtMillis", operation.createdAtMillis)
        operation.proof?.let { proof ->
            put("proof", JSONObject().apply {
                put("signer", proof.signer)
                put("signature", proof.signature)
                put("sources", JSONArray(proof.sources))
            })
        }
    }
}
