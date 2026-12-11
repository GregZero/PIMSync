package fr.pimsync.prototype

import android.accounts.Account
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SyncResult
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.CalendarContract.Events
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.ConflictHeads
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.VersionVector
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/**
 * Synchronise le calendrier « PIMSync » avec le journal : une opération par série d'événements
 * (objet `pimsync-event-*`, charge utile iCalendar). Même logique que les contacts :
 * on envoie d'abord les modifications locales (DIRTY), puis on applique le journal.
 */
class PimSyncCalendarSyncAdapter(private val context: Context) : AbstractThreadedSyncAdapter(context, true, false) {
    override fun onPerformSync(account: Account, extras: Bundle, authority: String, provider: ContentProviderClient, syncResult: SyncResult) {
        val preferences = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)
        // Tant que l'utilisateur n'a pas activé l'agenda, Android peut lancer ce synchroniseur : on ne fait rien.
        if (!preferences.getBoolean(PimSyncCalendar.PREFERENCE_ENABLED, false)) return
        try {
            check(PimSyncCalendar.hasPermissions(context)) { "Les autorisations Agenda sont nécessaires pour synchroniser l’agenda PIMSync." }
            val treeUri = preferences.getString("tree_uri", null)?.let(Uri::parse)
                ?: throw IOException("Choisissez d’abord le dossier PIMSync partagé dans l’application.")
            val root = DocumentFile.fromTreeUri(context, treeUri)?.takeIf { it.canRead() && it.canWrite() }
                ?: throw IOException("Le dossier PIMSync partagé n’est pas accessible.")
            val deviceId = DeviceIdentity.current(context, preferences)
            val store = SafOperationStore(context.contentResolver, root, deviceId)
            val journalRead = store.readAll()
            check(journalRead.invalidRecords.isEmpty()) {
                "Le journal contient un fichier incomplet ou écrit par une version plus récente de PIMSync. " +
                    "Attendez la fin de Syncthing ou mettez l’application à jour, puis relancez la synchronisation."
            }
            val engine = PimSyncEngine(store, deviceId)
            val calendarId = PimSyncCalendar.ensureCalendar(context, account)
            upload(calendarId, engine)
            download(calendarId, engine, deviceId)

            val all = engine.inspectAll()
            val inspections = all.filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }
            val journalCount = inspections.count { it.state is ObjectState.Current }
            val conflictCount = inspections.count { it.state is ObjectState.Conflict }
            val eventCount = localMasters(calendarId).size
            ConflictNotifier.update(context, preferences, PimSyncObjects.conflictIds(all))
            val notice = if (conflictCount > 0) " ATTENTION : $conflictCount conflit(s) d’agenda à résoudre (onglet Agenda)." else ""
            preferences.edit()
                .putInt(PimSyncCalendar.PREFERENCE_EVENT_COUNT, eventCount)
                .putInt(PimSyncCalendar.PREFERENCE_CONFLICT_COUNT, conflictCount)
                .putBoolean(PimSyncCalendar.PREFERENCE_LAST_OK, true)
                .apply()
            CalendarExport.runIfDue(context)
            save(preferences, "Réussite — journal : $journalCount événement(s) actif(s) ; Agenda Android : $eventCount événement(s) dans le calendrier PIMSync.$notice")
        } catch (error: Exception) {
            Log.e(TAG, "Synchronisation de l’agenda PIMSync impossible", error)
            preferences.edit().putBoolean(PimSyncCalendar.PREFERENCE_LAST_OK, false).apply()
            save(preferences, "Échec — ${error.message ?: error.javaClass.simpleName}")
            syncResult.stats.numIoExceptions++
        }
    }

    private fun save(preferences: android.content.SharedPreferences, result: String) {
        preferences.edit().putString(PimSyncCalendar.PREFERENCE_LAST_RESULT, result)
            .putLong(PimSyncCalendar.PREFERENCE_LAST_TIME, System.currentTimeMillis()).commit()
    }

    private data class Row(val id: Long, val syncId: String?, val dirty: Boolean, val deleted: Boolean, val version: String?, val originalId: Long?)

    private fun rows(selection: String, args: Array<String>): List<Row> =
        context.contentResolver.query(
            Events.CONTENT_URI,
            arrayOf(Events._ID, Events._SYNC_ID, Events.DIRTY, Events.DELETED, Events.SYNC_DATA1, Events.ORIGINAL_ID),
            selection, args, null
        )?.use { c ->
            buildList {
                while (c.moveToNext()) add(Row(c.getLong(0), c.getString(1), c.getInt(2) != 0, c.getInt(3) != 0, c.getString(4),
                    if (c.isNull(5)) null else c.getLong(5)))
            }
        } ?: emptyList()

    private fun localMasters(calendarId: Long) =
        rows("${Events.CALENDAR_ID} = ? AND ${Events.ORIGINAL_ID} IS NULL AND ${Events.DELETED} = 0", arrayOf(calendarId.toString()))

    private fun upload(calendarId: Long, engine: PimSyncEngine) {
        val dirty = rows("${Events.CALENDAR_ID} = ? AND ${Events.DIRTY} = 1", arrayOf(calendarId.toString()))
        val masterIds = dirty.map { it.originalId ?: it.id }.distinct()
        val eventsUri = PimSyncCalendar.syncUri(Events.CONTENT_URI)
        for (masterId in masterIds) {
            val master = rows("${Events._ID} = ?", arrayOf(masterId.toString())).firstOrNull()
            if (master == null || master.originalId != null) {
                // Exception orpheline : rien à envoyer, on la retire.
                dirty.filter { it.originalId == masterId }.forEach { PimSyncCalendar.deleteSeries(context, it.id) }
                continue
            }
            val ownId = master.syncId?.takeIf { it.startsWith(PimSyncCalendar.EVENT_PREFIX) }
            val base = decodeVersion(master.version)
            if (master.deleted) {
                if (ownId != null) engine.deleteFromBase(ownId, base)
                PimSyncCalendar.deleteSeries(context, masterId)
                continue
            }
            // Une exception supprimée revient à l'occurrence normale : on la retire avant de relire la série.
            context.contentResolver.delete(eventsUri, "${Events.ORIGINAL_ID} = ? AND ${Events.DELETED} = 1", arrayOf(masterId.toString()))
            val objectId = ownId ?: "${PimSyncCalendar.EVENT_PREFIX}${UUID.randomUUID()}"
            var series = PimSyncCalendar.readSeries(context, masterId)
            if (series.master.uid.isBlank()) series = series.copy(master = series.master.copy(uid = objectId))
            val operation = engine.upsertFromBase(objectId, ICalendarCodec.encode(series), base)
            context.contentResolver.update(eventsUri, ContentValues().apply {
                put(Events._SYNC_ID, objectId)
                put(Events.SYNC_DATA1, encodeVersion(operation.version))
                put(Events.UID_2445, series.master.uid)
                put(Events.DIRTY, 0)
            }, "${Events._ID} = ?", arrayOf(masterId.toString()))
            context.contentResolver.update(eventsUri, ContentValues().apply {
                put(Events.ORIGINAL_SYNC_ID, objectId)
                put(Events.DIRTY, 0)
            }, "${Events.ORIGINAL_ID} = ?", arrayOf(masterId.toString()))
        }
    }

    private fun download(calendarId: Long, engine: PimSyncEngine, ownDeviceId: String) {
        val local = localMasters(calendarId).filter { it.syncId != null }.associateBy { it.syncId!! }
        for (inspection in engine.inspectAll().filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }) {
            val existing = local[inspection.objectId]
            try {
                when (val state = inspection.state) {
                    is ObjectState.Current -> {
                        if (existing?.dirty == true) continue
                        if (existing == null || decodeVersion(existing.version) != state.operation.version) {
                            PimSyncCalendar.writeSeries(context, calendarId, existing?.id, ICalendarCodec.decodeOne(state.operation.payload.orEmpty()),
                                inspection.objectId, encodeVersion(state.operation.version))
                        }
                    }
                    is ObjectState.Deleted -> if (existing != null && !existing.dirty) PimSyncCalendar.deleteSeries(context, existing.id)
                    is ObjectState.Conflict -> if (existing == null) {
                        // Comme pour les contacts : l'événement reste visible pendant le conflit.
                        ConflictHeads.preferredForDisplay(state.concurrentOperations, ownDeviceId)?.let { shown ->
                            PimSyncCalendar.writeSeries(context, calendarId, null, ICalendarCodec.decodeOne(shown.payload.orEmpty()),
                                inspection.objectId, encodeVersion(shown.version))
                        }
                    }
                    ObjectState.Missing -> Unit
                }
            } catch (error: Exception) {
                // Un événement illisible ne doit pas bloquer les autres.
                Log.w(TAG, "Événement ${inspection.objectId} ignoré", error)
            }
        }
    }

    private fun decodeVersion(value: String?): VersionVector {
        if (value.isNullOrBlank()) return VersionVector()
        val json = JSONObject(value)
        return VersionVector(json.keys().asSequence().associateWith { json.getLong(it) })
    }

    private fun encodeVersion(version: VersionVector): String = JSONObject().apply {
        version.counters.forEach { (device, counter) -> put(device, counter) }
    }.toString()

    companion object {
        private const val TAG = "PimSyncCalendarSync"
    }
}

class PimSyncCalendarSyncService : Service() {
    private val syncAdapter by lazy { PimSyncCalendarSyncAdapter(this) }
    override fun onBind(intent: Intent?): IBinder = syncAdapter.syncAdapterBinder
}

/** Objets du journal que PIMSync synchronise, contacts et agenda confondus. */
object PimSyncObjects {
    fun isSynced(objectId: String) = objectId.startsWith(PimSyncContactsSyncAdapter.TEST_CONTACT_PREFIX) ||
        objectId.startsWith(PimSyncCalendar.EVENT_PREFIX)

    fun conflictIds(all: List<fr.pimsync.engine.ObjectInspection>): Set<String> =
        all.filter { isSynced(it.objectId) && it.state is ObjectState.Conflict }.map { it.objectId }.toSet()
}
