package fr.pimsync.prototype

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationReadResult
import fr.pimsync.engine.OperationStore
import fr.pimsync.engine.RecordPolicy
import fr.pimsync.engine.RecordVerdict
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Reads immutable records from every device journal and appends only to this device's journal.
 *
 * Le journal est dans le sous-dossier `data` du dossier choisi. Jusqu'à la 0.4.62, ce sous-dossier s'appelait
 * `PIMSync` ou `PIMSync-Commun` : les deux endroits sont lus, car un téléphone pas encore à jour,
 * ou un fichier que Syncthing apporte en retard, peut encore écrire dans l'ancien.
 */
class SafOperationStore(
    context: Context,
    private val selectedRoot: DocumentFile,
    private val ownDeviceId: String,
    /** Ancien sous-dossier du journal, qui dit aussi lequel c'est : Personnel ou Commun, jamais le même. */
    private val folder: String = PERSONAL
) : OperationStore {
    private val contentResolver: ContentResolver = context.contentResolver
    private val index = JournalIndex.of(context)

    /** Une ligne du dossier, obtenue en une seule requête pour tous les fichiers (DocumentFile en fait une par propriété). */
    private class Entry(val uri: Uri, val name: String, val isDirectory: Boolean, val modifiedAtMillis: Long, val size: Long)

    override fun readAll(): OperationReadResult {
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

        // Pendant un rangement, le même fichier peut exister aux deux endroits : une seule lecture suffit.
        val files = deviceFolders().flatMap { device ->
            val journal = child(device.uri, "operations") ?: return@flatMap emptyList()
            children(journal.uri).filter { !it.isDirectory && isOperationFile(it.name) }.map { "${device.name}/${it.name}" to it }
        }.groupBy({ it.first }, { it.second }).map { (path, copies) -> path to (copies.firstOrNull { it.size != 0L } ?: copies.first()) }
        index.load { uri, modified, size, operation -> memory.putIfAbsent(uri, Known(modified, size, operation)) }
        val learned = mutableListOf<JournalIndex.Entry>()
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
            if (json.optString("format") != OperationJson.FORMAT) {
                setAside(path, file, newerSchema = false)
                continue
            }
            try {
                val operation = OperationJson.decode(json)
                if (remember(file, operation)) learned += JournalIndex.Entry(file.uri, file.modifiedAtMillis, file.size, text)
                operations += operation
            } catch (_: Exception) {
                setAside(path, file, newerSchema = json.optInt("schemaVersion", 0) > Operation.CURRENT_SCHEMA_VERSION)
            }
        }

        index.save(learned)
        return OperationReadResult(operations, invalid.distinct(), ignored.distinct(), quarantined.distinct())
    }

    // --- Où est le journal ---

    private fun folderIn(parent: Uri, name: String): Entry? = child(parent, name)?.takeIf { it.isDirectory }

    /** Les emplacements possibles de `devices` : sous-dossier « data », ancien sous-dossier, ou le dossier choisi si c'est « data » lui-même. */
    private fun journals(old: String = folder): List<Entry> =
        (listOf(DATA, old).mapNotNull { folderIn(selectedRoot.uri, it)?.uri } + selectedRoot.uri).mapNotNull { folderIn(it, DEVICES) }

    /** Dossiers des appareils, à tous les emplacements. Un journal de l'autre sorte, posé là par erreur, n'est jamais lu. */
    private fun deviceFolders(): List<Entry> = journals().flatMap { children(it.uri) }
        .filter { it.isDirectory && isCommonDevice(it.name) == (folder == COMMON) }

    /** Là où le journal est déjà, sinon un sous-dossier « data » (choix de Greg). */
    private val writeRoot: Uri by lazy {
        val data = folderIn(selectedRoot.uri, DATA)
        when {
            data != null && folderIn(data.uri, DEVICES) != null -> data.uri
            folderIn(selectedRoot.uri, DEVICES) != null -> selectedRoot.uri
            else -> folderIn(selectedRoot.uri, folder)?.takeIf { folderIn(it.uri, DEVICES) != null }?.uri ?: ensureDirectory(selectedRoot.uri, DATA)
        }
    }

    /** Autre chose que PIMSync et Syncthing dans le dossier choisi : à confirmer avant de s'en servir. */
    fun holdsOtherFiles(): Boolean = children(selectedRoot.uri).any { !it.name.startsWith(".") && it.name !in setOf(DATA, DEVICES, PERSONAL, COMMON, "prototype-tests") }

    /** Vrai si le journal est encore, en tout ou partie, dans l'ancien sous-dossier. */
    fun isNested(): Boolean = folderIn(selectedRoot.uri, folder)?.let { folderIn(it.uri, DEVICES) } != null

    /** Le dossier choisi contient déjà le journal de l'autre sorte : Personnel au lieu de Commun, ou l'inverse. */
    fun holdsOtherKind(): Boolean {
        val other = if (folder == COMMON) PERSONAL else COMMON
        return folderIn(selectedRoot.uri, other)?.let { folderIn(it.uri, DEVICES) } != null ||
            journals().flatMap { children(it.uri) }.any { it.isDirectory && isCommonDevice(it.name) != (folder == COMMON) }
    }

    /**
     * Passe l'ancien sous-dossier dans « data », à la demande de l'utilisateur, quand tous les téléphones sont à jour.
     * Ce sont des déplacements : rien n'est réécrit, seul un double identique est retiré. Interrompu, il reste lisible et se reprend.
     */
    fun tidy() {
        check(android.os.Build.VERSION.SDK_INT >= 24) { "Android 7 ou plus récent est nécessaire." }
        val old = folderIn(selectedRoot.uri, folder) ?: return
        val data = ensureDirectory(selectedRoot.uri, DATA)
        children(old.uri).forEach { move(it, old.uri, data) }
        check(remaining(old) == 0) { "des fichiers existent aux deux endroits. Rien n’est perdu : PIMSync lit les deux." }
        if (children(old.uri).isEmpty()) runCatching { DocumentsContract.deleteDocument(contentResolver, old.uri) }
    }

    private fun remaining(entry: Entry): Int = if (!entry.isDirectory) 1 else children(entry.uri).sumOf(::remaining)

    @androidx.annotation.RequiresApi(24)
    private fun move(entry: Entry, from: Uri, to: Uri) {
        val existing = child(to, entry.name)
        if (existing == null) {
            checkNotNull(DocumentsContract.moveDocument(contentResolver, entry.uri, from, to)) { "Android a refusé le déplacement." }
        } else if (existing.isDirectory && entry.isDirectory) {
            children(entry.uri).forEach { move(it, entry.uri, existing.uri) }
            if (children(entry.uri).isEmpty()) runCatching { DocumentsContract.deleteDocument(contentResolver, entry.uri) }
        } else if (!existing.isDirectory && !entry.isDirectory && bytes(existing)?.let { it.contentEquals(bytes(entry) ?: return) } == true) {
            // Le même fichier aux deux endroits, à l'octet près : Syncthing a remis l'ancien pendant un rangement.
            runCatching { DocumentsContract.deleteDocument(contentResolver, entry.uri) }
        }
    }

    private fun bytes(entry: Entry): ByteArray? = runCatching { contentResolver.openInputStream(entry.uri)?.use { it.readBytes() } }.getOrNull()

    /** Dossier de ce téléphone et noms déjà présents, demandés une seule fois pour une série d'écritures. */
    private val journal: Uri by lazy {
        listOf(DEVICES, ownDeviceId, "operations").fold(writeRoot) { parent, name -> ensureDirectory(parent, name) }
    }
    private val ownNames: MutableSet<String> by lazy { children(journal).mapTo(mutableSetOf()) { it.name } }

    override fun append(operation: Operation) {
        check(operation.deviceId == ownDeviceId) { "A device may only append to its own journal" }
        val fileName = "op-${operation.operationId}.json"
        check(ownNames.add(fileName)) { "Operation ${operation.operationId} already exists" }
        val file = DocumentsContract.createDocument(contentResolver, journal, "application/json", fileName)
            ?: error("Le fournisseur SAF n’a pas créé le fichier d’opération")
        val json = OperationJson.encode(operation).toString()
        contentResolver.openOutputStream(file, "wt")
            ?.bufferedWriter(Charsets.UTF_8)
            ?.use { it.write(json) }
            ?: error("Le fournisseur SAF n’a pas ouvert le fichier en écriture")
    }

    // --- Images des fiches (fiche d'appel…) : un fichier par contenu, nommé par son empreinte, dans le dossier du
    // téléphone qui l'a envoyée. Les recopier dans chaque version d'une fiche ferait grossir le journal sans fin.

    private val blobs: MutableMap<String, Entry> by lazy {
        deviceFolders().mapNotNull { child(it.uri, BLOBS) }
            .flatMap { children(it.uri) }.filter { it.size != 0L }.associateByTo(mutableMapOf()) { it.name }
    }

    /** Contenu désigné par une référence `sha256:…` ; nul tant que Syncthing ne l'a pas entièrement apporté. */
    fun readBlob(reference: String): ByteArray? {
        val file = blobs[blobName(reference)] ?: return null
        val bytes = runCatching { contentResolver.openInputStream(file.uri)?.use { it.readBytes() } }.getOrNull()
        return bytes?.takeIf { ContactBlob.reference(it) == reference }
    }

    /** À appeler avant d'écrire l'opération qui y fait référence. */
    fun writeBlob(bytes: ByteArray): String {
        val reference = ContactBlob.reference(bytes)
        if (blobs[blobName(reference)]?.size == bytes.size.toLong() && readBlob(reference) != null) return reference
        val name = blobName(reference)
        val folder = listOf(DEVICES, ownDeviceId, BLOBS).fold(writeRoot) { parent, part -> ensureDirectory(parent, part) }
        // Un fichier du même nom ici ne peut être que le reste d'une écriture interrompue.
        val file = child(folder, name)?.uri ?: DocumentsContract.createDocument(contentResolver, folder, "application/octet-stream", name)
            ?: error("Le fournisseur SAF n’a pas créé le fichier d’image")
        contentResolver.openOutputStream(file, "wt")?.use { it.write(bytes) } ?: error("Le fournisseur SAF n’a pas ouvert le fichier d’image en écriture")
        blobs[name] = Entry(file, name, false, 0L, bytes.size.toLong())
        return reference
    }

    private fun blobName(reference: String) = reference.removePrefix(ContactBlob.PREFIX) + ".bin"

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

    private fun isOperationFile(name: String): Boolean = name.startsWith("op-") && name.endsWith(".json")

    companion object {
        const val PERSONAL = "PIMSync"
        const val COMMON = "PIMSync-Commun"
        private const val DATA = "data"
        private const val DEVICES = "devices"
        private const val READERS = 4
        private val COMMON_DEVICE = Regex("c-[0-9a-f]{32}")

        /** Un appareil a un nom tiré au hasard dans Commun, jamais dans Personnel : c'est ce qui distingue les deux journaux. */
        fun isCommonDevice(name: String) = COMMON_DEVICE.matches(name)

        private const val BLOBS = "images"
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

        private fun remember(file: Entry, operation: Operation): Boolean {
            if (file.modifiedAtMillis <= 0L || file.size < 0L) return false
            memory[file.uri] = Known(file.modifiedAtMillis, file.size, operation)
            return true
        }
    }
}
