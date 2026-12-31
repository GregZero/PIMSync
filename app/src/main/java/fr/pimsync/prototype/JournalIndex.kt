package fr.pimsync.prototype

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Log
import fr.pimsync.engine.Operation
import org.json.JSONObject
import java.io.File

/**
 * Copie locale des fichiers du journal déjà lus, pour ne pas les rouvrir un par un après chaque redémarrage de
 * l'application. Simple accélérateur : le dossier partagé reste la référence, un fichier dont la date ou la taille a
 * changé est relu, et l'index peut être effacé sans rien perdre. Hors des sauvegardes d'Android.
 */
class JournalIndex private constructor(private val file: File) {
    class Entry(val uri: Uri, val modifiedAtMillis: Long, val size: Long, val json: String)

    private var loaded = false

    /** Donne une seule fois par lancement les opérations gardées. */
    @Synchronized
    fun load(known: (Uri, Long, Long, Operation) -> Unit) {
        if (loaded) return
        loaded = true
        attempt { database ->
            database.query("operation", arrayOf("uri", "modified", "size", "json"), null, null, null, null, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val operation = runCatching { OperationJson.decode(JSONObject(cursor.getString(3))) }.getOrNull() ?: continue
                    known(Uri.parse(cursor.getString(0)), cursor.getLong(1), cursor.getLong(2), operation)
                }
            }
        }
    }

    @Synchronized
    fun save(entries: List<Entry>) {
        if (entries.isEmpty()) return
        attempt { database ->
            database.beginTransaction()
            try {
                // Une ligne trop longue ne pourrait plus être relue par Android : ce fichier sera simplement rouvert.
                entries.filter { it.json.length < MAX_ROW }.forEach { entry ->
                    database.replaceOrThrow("operation", null, ContentValues().apply {
                        put("uri", entry.uri.toString())
                        put("modified", entry.modifiedAtMillis)
                        put("size", entry.size)
                        put("json", entry.json)
                    })
                }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
    }

    /** L'index ne doit jamais empêcher une synchro : en cas de souci, on l'efface et on relit le dossier. */
    private fun attempt(work: (SQLiteDatabase) -> Unit) {
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
                database.execSQL("CREATE TABLE IF NOT EXISTS operation (uri TEXT PRIMARY KEY, modified INTEGER NOT NULL, size INTEGER NOT NULL, json TEXT NOT NULL)")
                work(database)
            }
        } catch (error: Exception) {
            Log.w("PimSyncIndex", "Index du journal ignoré", error)
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    companion object {
        private const val MAX_ROW = 400_000
        private var instance: JournalIndex? = null

        @Synchronized
        fun of(context: Context): JournalIndex = instance ?: JournalIndex(
            File(context.applicationContext.noBackupFilesDir, "journal-index.db")
        ).also { instance = it }
    }
}
