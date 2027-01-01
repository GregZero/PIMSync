package fr.pimsync.prototype

import android.accounts.Account
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract.Events
import android.util.Log
import fr.pimsync.engine.VersionVector
import org.json.JSONObject

/** Agendas partagés par les proches, dans le compte Commun : un calendrier Android par agenda, modifiable avec son mot de passe. */
class SharedCalendarSync(
    private val context: Context, private val session: CommonFolder.Session, private val account: Account = PimSyncAccount.common()
) {
    private val eventsUri = PimSyncCalendar.syncUri(Events.CONTENT_URI, account)

    private class Row(val id: Long, val sharedId: String?, val dirty: Boolean, val deleted: Boolean, val version: String?, val originalId: Long?, val calendarId: Long)

    private fun rows(selection: String, args: Array<String>? = null): List<Row> = checkNotNull(context.contentResolver.query(
        Events.CONTENT_URI,
        arrayOf(Events._ID, Events._SYNC_ID, Events.DIRTY, Events.DELETED, Events.SYNC_DATA1, Events.ORIGINAL_ID, Events.CALENDAR_ID), selection, args, null
    )) { "l’agenda d’Android ne répond pas." }.use { c ->
        buildList { while (c.moveToNext()) add(Row(c.getLong(0), c.getString(1), c.getInt(2) != 0, c.getInt(3) != 0, c.getString(4), if (c.isNull(5)) null else c.getLong(5), c.getLong(6))) }
    }

    private fun inCalendars(ids: Collection<Long>) = "${Events.CALENDAR_ID} IN (${ids.joinToString(",").ifEmpty { "-1" }})"

    private fun ours(): Map<Long, String> = PimSyncCalendar.ourCalendars(context, account).mapNotNull { (id, name) -> name?.let { id to it } }.toMap()

    /** Envoie les modifications permises ; les autres sont retirées et la version de Commun reviendra. */
    fun upload() {
        val calendars = ours()
        val dirty = rows("${inCalendars(calendars.keys)} AND ${Events.DIRTY} = 1")
        for (masterId in dirty.map { it.originalId ?: it.id }.distinct()) {
            val master = rows("${Events._ID} = ?", arrayOf(masterId.toString())).firstOrNull()
            val calendar = master?.let { session.inbox.calendars[calendars[it.calendarId]] }
            val key = calendar?.let { CommonFolder.editKey(context, it) }
            if (master == null || calendar == null || key == null) {
                dirty.filter { it.id == masterId || it.originalId == masterId }.forEach { PimSyncCalendar.deleteSeries(context, it.id, account) }
                continue
            }
            val known = master.sharedId?.takeIf { it.startsWith(SharedIds.EVENT) && SharedIds.calendarOf(it) == calendar.id }
            val base = decodeVersion(master.version)
            if (master.deleted) {
                if (known != null) session.journal.signing(key) { session.engine.deleteFromBase(known, base) }
                PimSyncCalendar.deleteSeries(context, masterId, account)
                continue
            }
            context.contentResolver.delete(eventsUri, "${Events.ORIGINAL_ID} = ? AND ${Events.DELETED} = 1", arrayOf(masterId.toString()))
            val sharedId = known ?: SharedIds.newEvent(calendar.id)
            var series = PimSyncCalendar.readSeries(context, masterId)
            if (series.master.uid.isBlank()) series = series.copy(master = series.master.copy(uid = SharedIds.personalEvent(sharedId)))
            val clear = ICalendarCodec.encode(series)
            val payload = if (calendar.isPrivate) SharedEvent.seal(clear, checkNotNull(CommonFolder.readKey(context, calendar))) else clear
            val version = session.journal.signing(key) { session.engine.upsertFromBase(sharedId, payload, base) }.version
            context.contentResolver.update(eventsUri, ContentValues().apply {
                put(Events._SYNC_ID, sharedId); put(Events.SYNC_DATA1, encodeVersion(version)); put(Events.UID_2445, series.master.uid); put(Events.DIRTY, 0)
            }, "${Events._ID} = ?", arrayOf(masterId.toString()))
            context.contentResolver.update(eventsUri, ContentValues().apply { put(Events.ORIGINAL_SYNC_ID, sharedId); put(Events.DIRTY, 0) },
                "${Events.ORIGINAL_ID} = ?", arrayOf(masterId.toString()))
        }
    }

    /** Ancien compte Commun : ses modifications partent, puis ses agendas laissent la place à ceux du nouveau compte. */
    fun leave() {
        upload()
        ours().keys.filterNot { PimSyncCalendar.hasPendingChanges(context, it) }.forEach { PimSyncCalendar.deleteCalendar(context, it, account) }
    }

    /** Affiche les agendas reçus ; renvoie leur nombre. Un agenda protégé n'apparaît qu'une fois son mot de passe saisi. */
    fun show(): Int {
        val keys = session.inbox.calendars.mapValues { (_, calendar) -> CommonFolder.readKey(context, calendar) }
        val open = session.inbox.calendars.mapNotNull { (id, calendar) ->
            (if (calendar.isPrivate) keys[id]?.let(calendar::open) else calendar)?.let { id to it }
        }.toMap()
        val shown = open.mapValues { (id, calendar) ->
            val from = session.inbox.members.getValue(SharedIds.ownerOf(id)).name
            PimSyncCalendar.ensureNamed(context, id, "${calendar.name} ($from)", calendar.color, CommonFolder.editKey(context, calendar) == null, account)
        }
        ours().filterValues { it !in shown }.keys.forEach { PimSyncCalendar.deleteCalendar(context, it, account) }
        val local = rows("${inCalendars(shown.values)} AND ${Events.ORIGINAL_ID} IS NULL").filter { it.sharedId != null }.associateBy { it.sharedId!! }
        val wanted = session.inbox.events().filterKeys { SharedIds.calendarOf(it) in shown }
        for ((id, operation) in wanted) {
            val existing = local[id]
            if (existing?.dirty == true || (existing != null && decodeVersion(existing.version) == operation.version)) continue
            try {
                val calendar = SharedIds.calendarOf(id)
                val clear = checkNotNull(SharedEvent.open(operation.payload.orEmpty(), keys[calendar])) { "illisible avec ce mot de passe" }
                PimSyncCalendar.writeSeries(context, shown.getValue(calendar), existing?.id, ICalendarCodec.decodeOne(clear), id,
                    encodeVersion(operation.version), account)
            } catch (error: Exception) {
                Log.w("PimSyncCommun", "Événement $id ignoré", error)
            }
        }
        local.filter { (id, row) -> id !in wanted && !row.dirty }.values.forEach { PimSyncCalendar.deleteSeries(context, it.id, account) }
        return shown.size
    }

    private fun decodeVersion(value: String?): VersionVector {
        if (value.isNullOrBlank()) return VersionVector()
        val json = JSONObject(value)
        return VersionVector(json.keys().asSequence().associateWith { json.getLong(it) })
    }

    private fun encodeVersion(version: VersionVector): String =
        JSONObject().apply { version.counters.forEach { (device, counter) -> put(device, counter) } }.toString()
}
