package fr.pimsync.prototype

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationKind
import fr.pimsync.engine.OperationReadResult
import fr.pimsync.engine.OperationStore
import fr.pimsync.engine.RecordPolicy
import fr.pimsync.engine.RecordVerdict
import fr.pimsync.engine.VersionVector
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Reads immutable records from every device journal and appends only to this device's journal. */
class SafOperationStore(
    private val contentResolver: ContentResolver,
    private val selectedRoot: DocumentFile,
    private val ownDeviceId: String
) : OperationStore {

    /** Une ligne du dossier, obtenue en une seule requête pour tous les fichiers (DocumentFile en fait une par propriété). */
    private class Entry(val uri: Uri, val name: String, val isDirectory: Boolean, val modifiedAtMillis: Long, val size: Long)

    override fun readAll(): OperationReadResult {
        val devices = child(selectedRoot.uri, "PIMSync")?.let { child(it.uri, "devices") } ?: return OperationReadResult(emptyList())
        val operations = mutableListOf<Operation>()
        val invalid = mutableListOf<String>()
        val ignored = mutableListOf<String>()
        val quarantined = mutableListOf<String>()
        val now = System.currentTimeMillis()

        // A file that cannot be read as an operation stops writes while it may still be incomplete or needs a
        // newer app, but a complete file that stays unusable for good is set aside instead of blocking forever.
        fun setAside(path: String, file: Entry, newerSchema: Boolean) {
            val verdict = RecordPolicy.verdict(
                dataLevelFailure = true,
                newerSchema = newerSchema,
                modifiedAtMillis = file.modifiedAtMillis,
                nowMillis = now
            )
            if (verdict == RecordVerdict.QUARANTINE) quarantined += path else invalid += path
        }

        val files = children(devices.uri).filter { it.isDirectory }.flatMap { device ->
            val journal = child(device.uri, "operations") ?: return@flatMap emptyList()
            children(journal.uri).filter { !it.isDirectory && isOperationFile(it.name) }.map { "${device.name}/${it.name}" to it }
        }
        val texts = readTexts(files.map { it.second }.filter { cached(it) == null })
        for ((path, file) in files) {
            val known = cached(file)
            if (known != null) {
                operations += known
                continue
            }
            // Replicated files can be observed before Syncthing has finished writing them: retry later.
            val text = texts[file.uri]
            if (text == null) {
                invalid += path
                continue
            }
            val json = try {
                JSONObject(text)
            } catch (_: JSONException) {
                setAside(path, file, newerSchema = false)
                continue
            }
            if (json.optString("type") == "prototype-check") {
                ignored += path
                continue
            }
            if (json.optString("format") != FORMAT) {
                setAside(path, file, newerSchema = false)
                continue
            }
            try {
                val operation = decode(json)
                remember(file, operation)
                operations += operation
            } catch (_: Exception) {
                setAside(path, file, newerSchema = json.optInt("schemaVersion", 0) > Operation.CURRENT_SCHEMA_VERSION)
            }
        }

        return OperationReadResult(operations, invalid.distinct(), ignored.distinct(), quarantined.distinct())
    }

    override fun append(operation: Operation) {
        check(operation.deviceId == ownDeviceId) { "A device may only append to its own journal" }
        val journal = listOf("PIMSync", "devices", ownDeviceId, "operations")
            .fold(selectedRoot.uri) { parent, name -> ensureDirectory(parent, name) }
        val fileName = "op-${operation.operationId}.json"
        check(child(journal, fileName) == null) { "Operation ${operation.operationId} already exists" }
        val file = DocumentsContract.createDocument(contentResolver, journal, "application/json", fileName)
            ?: error("Le fournisseur SAF n’a pas créé le fichier d’opération")
        val json = encode(operation).toString()
        contentResolver.openOutputStream(file, "wt")
            ?.bufferedWriter(Charsets.UTF_8)
            ?.use { it.write(json) }
            ?: error("Le fournisseur SAF n’a pas ouvert le fichier en écriture")
    }

    private fun children(directory: Uri): List<Entry> {
        val listing = DocumentsContract.buildChildDocumentsUriUsingTree(directory, DocumentsContract.getDocumentId(directory))
        val cursor = contentResolver.query(listing, COLUMNS, null, null, null)
            ?: throw IOException("Le dossier PIMSync partagé ne répond pas.")
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) add(Entry(
                    uri = DocumentsContract.buildDocumentUriUsingTree(directory, c.getString(0)),
                    name = c.getString(1).orEmpty(),
                    isDirectory = c.getString(2) == Document.MIME_TYPE_DIR,
                    modifiedAtMillis = if (c.isNull(3)) 0L else c.getLong(3),
                    size = if (c.isNull(4)) -1L else c.getLong(4)
                ))
            }
        }
    }

    private fun child(directory: Uri, name: String): Entry? = children(directory).firstOrNull { it.name == name }

    private fun ensureDirectory(parent: Uri, name: String): Uri {
        val existing = child(parent, name)
        if (existing != null) {
            check(existing.isDirectory) { "'$name' existe mais n’est pas un dossier" }
            return existing.uri
        }
        return DocumentsContract.createDocument(contentResolver, parent, Document.MIME_TYPE_DIR, name)
            ?: error("Impossible de créer le dossier '$name' via SAF")
    }

    /** Lit plusieurs fichiers à la fois : l'essentiel du temps est l'attente du fournisseur de documents. */
    private fun readTexts(files: List<Entry>): Map<Uri, String?> {
        if (files.isEmpty()) return emptyMap()
        val pool = Executors.newFixedThreadPool(minOf(READERS, files.size))
        try {
            return files.map { file ->
                file.uri to pool.submit(Callable {
                    try {
                        contentResolver.openInputStream(file.uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    } catch (_: Exception) {
                        null
                    }
                })
            }.associate { (uri, text) -> uri to text.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun decode(json: JSONObject): Operation {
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
            createdAtMillis = json.getLong("createdAtMillis")
        )
    }

    private fun encode(operation: Operation) = JSONObject().apply {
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
    }

    private fun isOperationFile(name: String): Boolean = name.startsWith("op-") && name.endsWith(".json")

    companion object {
        private const val FORMAT = "pimsync-operation-v1"
        private const val READERS = 4
        private val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE
        )

        /**
         * Opérations déjà lues, gardées en mémoire tant que l'application tourne : un fichier du journal ne change
         * plus une fois complet. La date et la taille font relire un fichier que Syncthing aurait remplacé.
         */
        private class Known(val modifiedAtMillis: Long, val size: Long, val operation: Operation)
        private val memory = ConcurrentHashMap<Uri, Known>()

        private fun cached(file: Entry): Operation? = memory[file.uri]
            ?.takeIf { it.modifiedAtMillis == file.modifiedAtMillis && it.size == file.size }?.operation

        private fun remember(file: Entry, operation: Operation) {
            if (file.modifiedAtMillis > 0L && file.size >= 0L) memory[file.uri] = Known(file.modifiedAtMillis, file.size, operation)
        }
    }
}
