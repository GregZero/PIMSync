package fr.pimsync.prototype

import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationReadResult
import fr.pimsync.engine.OperationStore
import fr.pimsync.engine.PimSyncEngine
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.io.inputstream.ZipInputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Contenu d'une sauvegarde. [keys] (clés des agendas privés) n'est écrit que dans une archive protégée. */
class BackupContent(
    val device: String,
    val createdAtMillis: Long,
    val operations: List<Operation>,
    val settings: Map<String, Any>,
    val keys: Map<String, String> = emptyMap(),
    val contactsVcf: ByteArray? = null,
    val calendarsIcs: ByteArray? = null
)

/** L'archive est protégée : il faut un mot de passe, ou celui donné est faux. */
class BackupPasswordException(val wrong: Boolean) : IOException(if (wrong) "Mot de passe incorrect." else "Cette sauvegarde est protégée par un mot de passe.")

/** Lecture et écriture de l'archive .zip (AES-256 si un mot de passe est donné), sans dépendance à Android. */
object BackupArchive {
    private const val FORMAT = "pimsync-backup-v1"
    private const val INFO = "pimsync.json"
    private const val HISTORY = "historique.json"
    private const val KEYS = "cles-agendas-prives.json"
    private const val CONTACTS = "contacts.vcf"
    private const val CALENDARS = "agendas.ics"
    /** Garde-fou contre une archive piégée ou abîmée qui remplirait la mémoire. */
    private const val MAX_BYTES = 100L * 1024L * 1024L

    fun write(content: BackupContent, password: CharArray?, out: OutputStream) {
        val zip = if (password == null) ZipOutputStream(out) else ZipOutputStream(out, password)
        fun entry(name: String, bytes: ByteArray) {
            zip.putNextEntry(ZipParameters().apply {
                fileNameInZip = name
                compressionMethod = CompressionMethod.DEFLATE
                if (password != null) {
                    isEncryptFiles = true
                    encryptionMethod = EncryptionMethod.AES
                    aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                }
            })
            zip.write(bytes)
            zip.closeEntry()
        }
        zip.use {
            entry(INFO, JSONObject().put("format", FORMAT).put("appareil", content.device)
                .put("date", content.createdAtMillis).put("reglages", JSONObject(content.settings)).toString(2).toByteArray())
            entry(HISTORY, JSONArray().apply { content.operations.forEach { put(OperationJson.encode(it)) } }.toString().toByteArray())
            content.contactsVcf?.let { entry(CONTACTS, it) }
            content.calendarsIcs?.let { entry(CALENDARS, it) }
            if (password != null && content.keys.isNotEmpty()) entry(KEYS, JSONObject(content.keys as Map<*, *>).toString().toByteArray())
        }
    }

    fun read(input: InputStream, password: CharArray?): BackupContent {
        val files = mutableMapOf<String, ByteArray>()
        var total = 0L
        try {
            val zip = if (password == null) ZipInputStream(input) else ZipInputStream(input, password)
            zip.use {
                while (true) {
                    val header = zip.nextEntry ?: break
                    if (header.isDirectory) continue
                    if (header.isEncrypted && password == null) throw BackupPasswordException(wrong = false)
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_BYTES) throw IOException("Cette archive est trop volumineuse.")
                        out.write(buffer, 0, count)
                    }
                    files[header.fileName] = out.toByteArray()
                }
            }
        } catch (error: ZipException) {
            if (error.type == ZipException.Type.WRONG_PASSWORD) throw BackupPasswordException(wrong = password != null)
            throw IOException("Cette archive est abîmée ou n’est pas une sauvegarde PIMSync.", error)
        }
        fun text(name: String) = files[name]?.toString(Charsets.UTF_8)
        val info = text(INFO)?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (info?.optString("format") != FORMAT) throw IOException("Ce fichier n’est pas une sauvegarde PIMSync, ou il vient d’une version plus récente.")
        val history = JSONArray(text(HISTORY) ?: throw IOException("Cette sauvegarde est incomplète."))
        val settings = info.optJSONObject("reglages") ?: JSONObject()
        val keys = text(KEYS)?.let(::JSONObject) ?: JSONObject()
        return BackupContent(
            device = info.optString("appareil"),
            createdAtMillis = info.optLong("date"),
            operations = (0 until history.length()).map { OperationJson.decode(history.getJSONObject(it)) },
            settings = settings.keys().asSequence().associateWith { settings.get(it) },
            keys = keys.keys().asSequence().associateWith { keys.getString(it) },
            contactsVcf = files[CONTACTS],
            calendarsIcs = files[CALENDARS]
        )
    }

    /** Moteur en lecture seule sur l'historique sauvegardé. */
    fun engineOf(content: BackupContent) = PimSyncEngine(object : OperationStore {
        override fun readAll() = OperationReadResult(content.operations)
        override fun append(operation: Operation) = error("Une sauvegarde ne se modifie pas")
    }, "sauvegarde")
}
