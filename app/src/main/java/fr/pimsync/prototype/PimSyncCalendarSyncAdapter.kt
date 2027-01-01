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
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.SnapshotStore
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
    override fun onPerformSync(account: Account, extras: Bundle, authority: String, provider: ContentProviderClient, syncResult: SyncResult) =
        Busy.sync(authority, "Synchronisation de l’agenda…") {
            JournalLock.write {
                synchronize(PimSyncAccount.account(), syncResult)
                // Pas pendant la synchro de l'ancien compte Commun lui-même : Android l'interromprait.
                if (account == PimSyncAccount.account()) CommonFolder.dropLegacyAccount(context)
            }
            if (account == PimSyncAccount.account()) PimSyncSchedule.noteRun(context, authority, extras)
        }

    private fun synchronize(account: Account, syncResult: SyncResult) {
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
            val store = SnapshotStore(SafOperationStore(context, root, deviceId))
            val journalRead = store.readAll()
            check(journalRead.invalidRecords.isEmpty()) {
                "Le journal contient un fichier incomplet ou écrit par une version plus récente de PIMSync. " +
                    "Attendez la fin de Syncthing ou mettez l’application à jour, puis relancez la synchronisation."
            }
            val engine = PimSyncEngine(store, deviceId)
            val inspected = engine.inspectAll().associateBy { it.objectId }
            val defs = readDefinitions(inspected.values.toList(), deviceId)
            val calendars = applyCalendars(account, defs) { ShareMark.of(inspected[ShareMark.id(it.objectId)]).covers(it) }
            upload(calendars, defs, engine)
            download(calendars, engine, deviceId)
            if (CommonFolder.syncCalendars(context, engine)) download(calendars, engine, deviceId)
            BirthdayCalendar.refresh(context)

            val all = engine.inspectAll()
            val inspections = all.filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }
            val journalCount = inspections.count { it.state is ObjectState.Current }
            val conflictCount = inspections.count { it.state is ObjectState.Conflict }
            val eventCount = localMasters(calendars.values).size
            ConflictNotifier.update(context, preferences, PimSyncObjects.conflictIds(all))
            val notice = if (conflictCount > 0) " ATTENTION : $conflictCount conflit(s) d’agenda à résoudre (onglet Agenda)." else ""
            preferences.edit()
                .putInt(PimSyncCalendar.PREFERENCE_EVENT_COUNT, eventCount)
                .putInt(PimSyncCalendar.PREFERENCE_CONFLICT_COUNT, conflictCount)
                .putBoolean(PimSyncCalendar.PREFERENCE_LAST_OK, true)
                .apply()
            Backup.runIfDue(context)
            save(preferences, "Réussite — journal : $journalCount événement(s) actif(s) ; Agenda Android : $eventCount événement(s) dans ${calendars.size} agenda(s) PIMSync affiché(s) ici.$notice")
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

    private data class Row(val id: Long, val syncId: String?, val dirty: Boolean, val deleted: Boolean, val version: String?,
        val originalId: Long?, val calendarId: Long)

    private fun rows(selection: String, args: Array<String>?): List<Row> =
        context.contentResolver.query(
            Events.CONTENT_URI,
            arrayOf(Events._ID, Events._SYNC_ID, Events.DIRTY, Events.DELETED, Events.SYNC_DATA1, Events.ORIGINAL_ID, Events.CALENDAR_ID),
            selection, args, null
        )?.use { c ->
            buildList {
                while (c.moveToNext()) add(Row(c.getLong(0), c.getString(1), c.getInt(2) != 0, c.getInt(3) != 0, c.getString(4),
                    if (c.isNull(5)) null else c.getLong(5), c.getLong(6)))
            }
        } ?: emptyList()

    private fun inCalendars(ids: Collection<Long>) = "${Events.CALENDAR_ID} IN (${ids.joinToString(",").ifEmpty { "-1" }})"

    private fun localMasters(calendarIds: Collection<Long>) =
        rows("${inCalendars(calendarIds)} AND ${Events.ORIGINAL_ID} IS NULL AND ${Events.DELETED} = 0", null)

    /** Agendas décrits dans le journal, plus l'agenda par défaut ; un agenda supprimé disparaît. */
    private fun readDefinitions(all: List<ObjectInspection>, ownDeviceId: String): Map<String, CalendarDef> {
        val defs = linkedMapOf(CalendarDefs.DEFAULT_ID to CalendarDefs.default())
        for (inspection in all.filter { it.objectId.startsWith(CalendarDefs.PREFIX) }) {
            val payload = when (val state = inspection.state) {
                is ObjectState.Current -> state.operation.payload
                is ObjectState.Conflict -> ConflictHeads.preferredForDisplay(state.concurrentOperations, ownDeviceId)?.payload
                is ObjectState.Deleted -> { defs.remove(inspection.objectId); null }
                ObjectState.Missing -> null
            } ?: continue
            runCatching { CalendarDefs.decode(inspection.objectId, payload) }.getOrNull()?.let { defs[it.objectId] = it }
        }
        return defs
    }

    /** Crée, met à jour ou retire les calendriers Android selon les agendas et leur mode ici. Renvoie agenda → calendrier. */
    private fun applyCalendars(account: Account, defs: Map<String, CalendarDef>, isShared: (CalendarDef) -> Boolean): Map<String, Long> {
        val shown = linkedMapOf<String, Long>()
        for (def in defs.values) {
            if (!CalendarSettings.visible(context, def)) continue
            val readOnly = CalendarSettings.mode(context, def.objectId) == CalendarMode.READ_ONLY
            val name = PimSyncCalendar.shownName(def, isShared(def))
            shown[def.objectId] = PimSyncCalendar.ensureNamed(context, PimSyncCalendar.androidName(def.objectId), name, def.color, readOnly, account)
        }
        PimSyncCalendar.ourCalendars(context, account).forEach { (id, name) ->
            val defId = PimSyncCalendar.defIdOf(name)
            // Agenda devenu privé ailleurs : on garde les modifications pas encore envoyées jusqu'à la saisie du mot de passe.
            val def = defs[defId]
            if (def != null && def.isPrivate && CalendarSettings.key(context, def) == null &&
                CalendarSettings.mode(context, def.objectId) != CalendarMode.HIDDEN && PimSyncCalendar.hasPendingChanges(context, id)) return@forEach
            if (name != PimSyncCalendar.BIRTHDAYS_NAME && (defId == null || defId !in shown)) PimSyncCalendar.deleteCalendar(context, id, account)
        }
        return shown
    }

    private fun upload(calendars: Map<String, Long>, defs: Map<String, CalendarDef>, engine: PimSyncEngine) {
        val byCalendar = calendars.entries.associate { (defId, id) -> id to defId }
        val dirty = rows("${inCalendars(calendars.values)} AND ${Events.DIRTY} = 1", null)
        val masterIds = dirty.map { it.originalId ?: it.id }.distinct()
        val eventsUri = PimSyncCalendar.syncUri(Events.CONTENT_URI)
        for (masterId in masterIds) {
            val master = rows("${Events._ID} = ?", arrayOf(masterId.toString())).firstOrNull()
            if (master == null || master.originalId != null) {
                // Exception orpheline : rien à envoyer, on la retire.
                dirty.filter { it.originalId == masterId }.forEach { PimSyncCalendar.deleteSeries(context, it.id) }
                continue
            }
            val defId = byCalendar[master.calendarId] ?: continue
            if (CalendarSettings.mode(context, defId) == CalendarMode.READ_ONLY) {
                // Lecture seule sur cet appareil : on annule la modification, le journal la réécrira.
                PimSyncCalendar.deleteSeries(context, masterId)
                continue
            }
            val ownId = master.syncId?.takeIf { it.startsWith(PimSyncCalendar.EVENT_PREFIX) }
            val base = decodeVersion(master.version)
            if (master.deleted) {
                if (ownId != null) engine.deleteFromBase(ownId, base)
                PimSyncCalendar.deleteSeries(context, masterId)
                continue
            }
            val def = defs[defId]
            val key = if (def != null && def.isPrivate) CalendarSettings.key(context, def) ?: continue else null
            // Une exception supprimée revient à l'occurrence normale : on la retire avant de relire la série.
            context.contentResolver.delete(eventsUri, "${Events.ORIGINAL_ID} = ? AND ${Events.DELETED} = 1", arrayOf(masterId.toString()))
            val objectId = ownId ?: "${PimSyncCalendar.EVENT_PREFIX}${UUID.randomUUID()}"
            var series = PimSyncCalendar.readSeries(context, masterId)
            if (series.master.uid.isBlank()) series = series.copy(master = series.master.copy(uid = objectId))
            val operation = engine.upsertFromBase(objectId, EventPayload.wrap(defId, series, key), base)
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

    private fun download(calendars: Map<String, Long>, engine: PimSyncEngine, ownDeviceId: String) {
        val local = localMasters(calendars.values).filter { it.syncId != null }.associateBy { it.syncId!! }
        val keyFor = { defId: String -> CalendarSettings.key(context, defId) }
        for (inspection in engine.inspectAll().filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }) {
            val existing = local[inspection.objectId]
            try {
                val shown = when (val state = inspection.state) {
                    is ObjectState.Current -> state.operation
                    // Comme pour les contacts : pendant un conflit, l'événement reste visible, on n'écrase pas la version locale.
                    is ObjectState.Conflict -> if (existing == null) ConflictHeads.preferredForDisplay(state.concurrentOperations, ownDeviceId) else null
                    is ObjectState.Deleted -> {
                        if (existing != null && !existing.dirty) PimSyncCalendar.deleteSeries(context, existing.id)
                        null
                    }
                    ObjectState.Missing -> null
                } ?: continue
                if (existing?.dirty == true) continue
                val payload = shown.payload.orEmpty()
                val target = calendars[EventPayload.calendarOf(payload)]
                val series = if (target != null) EventPayload.unwrap(payload, keyFor) else null
                if (target == null || series == null) {
                    // Agenda masqué, supprimé ou verrouillé sur cet appareil : l'événement n'y est pas affiché.
                    if (existing != null) PimSyncCalendar.deleteSeries(context, existing.id)
                    continue
                }
                val version = encodeVersion(shown.version)
                if (existing != null && existing.calendarId != target) {
                    // Changement d'agenda : on recrée l'événement dans le bon calendrier.
                    PimSyncCalendar.deleteSeries(context, existing.id)
                    PimSyncCalendar.writeSeries(context, target, null, series, inspection.objectId, version)
                } else if (existing == null || decodeVersion(existing.version) != shown.version) {
                    PimSyncCalendar.writeSeries(context, target, existing?.id, series, inspection.objectId, version)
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

open class PimSyncCalendarSyncService : Service() {
    private val syncAdapter by lazy { PimSyncCalendarSyncAdapter(this) }
    override fun onBind(intent: Intent?): IBinder = syncAdapter.syncAdapterBinder
}

/** Le même, déclaré pour le type de compte de Commun : Android en veut un par type. */
class PimSyncCommonCalendarSyncService : PimSyncCalendarSyncService()

/** Objets du journal que PIMSync synchronise, contacts et agenda confondus. */
object PimSyncObjects {
    /**
     * Préfixe historique des contacts, gardé à l'écriture : un téléphone resté sur une ancienne version ignore les autres.
     * Il ne limite rien, toute fiche du compte PIMSync le reçoit.
     */
    const val CONTACT_PREFIX = "pimsync-test-"
    /** Déjà lu ici, pour pouvoir l'écrire quand plus aucun téléphone n'aura d'ancienne version. */
    private const val NEXT_CONTACT_PREFIX = "pimsync-contact-"

    fun isContact(objectId: String) = objectId.startsWith(CONTACT_PREFIX) || objectId.startsWith(NEXT_CONTACT_PREFIX)

    /** Identifiant sans préfixe. */
    fun contactPart(objectId: String) = objectId.removePrefix(CONTACT_PREFIX).removePrefix(NEXT_CONTACT_PREFIX)

    fun isSynced(objectId: String) = isContact(objectId) || objectId.startsWith(PimSyncCalendar.EVENT_PREFIX)

    fun conflictIds(all: List<fr.pimsync.engine.ObjectInspection>): Set<String> =
        all.filter { isSynced(it.objectId) && it.state is ObjectState.Conflict }.map { it.objectId }.toSet()
}
