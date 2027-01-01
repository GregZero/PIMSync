package fr.pimsync.prototype

import android.Manifest
import android.accounts.Account
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import java.util.TimeZone

/**
 * Accès au fournisseur Agenda d'Android : calendrier « PIMSync » du compte PIMSync, lecture d'une série
 * (événement + exceptions + rappels) de n'importe quel calendrier, écriture d'une série dans PIMSync.
 * Les autres calendriers (Google, Samsung…) ne sont lus que pour l'import ou l'export lancés par l'utilisateur.
 */
object PimSyncCalendar {
    const val EVENT_PREFIX = "pimsync-event-"
    const val PREFERENCE_ENABLED = "calendar_enabled"
    const val PREFERENCE_LAST_RESULT = "calendar_sync_last_result"
    const val PREFERENCE_LAST_TIME = "calendar_sync_last_time"
    const val PREFERENCE_LAST_OK = "calendar_sync_last_ok"
    const val PREFERENCE_EVENT_COUNT = "calendar_sync_last_event_count"
    const val PREFERENCE_CONFLICT_COUNT = "calendar_sync_last_conflict_count"
    const val notReadyMessage = "Active d’abord l’agenda PIMSync (onglet Agenda), puis recommence."
    /** Nom technique (colonne NAME) du calendrier Android de l'agenda par défaut ; les autres portent leur objectId. */
    private const val CALENDAR_NAME = "pimsync"
    const val BIRTHDAYS_NAME = "pimsync-birthdays"
    const val PREFERENCE_BIRTHDAYS = "calendar_birthdays_enabled"

    fun androidName(defId: String) = if (defId == CalendarDefs.DEFAULT_ID) CALENDAR_NAME else defId
    fun defIdOf(androidName: String?) = when (androidName) {
        CALENDAR_NAME -> CalendarDefs.DEFAULT_ID
        null, BIRTHDAYS_NAME -> null
        else -> androidName.takeIf { it.startsWith(CalendarDefs.PREFIX) }
    }
    private const val DAY = 24L * 60L * 60L * 1000L

    data class CalendarInfo(val id: Long, val name: String, val accountName: String?, val accountType: String?)
    data class EventRow(val id: Long, val title: String, val start: Long, val allDay: Boolean, val recurring: Boolean, val last: Long? = null)

    fun hasPermissions(context: Context) = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun ready(context: Context) = hasPermissions(context) &&
        context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).getBoolean(PREFERENCE_ENABLED, false)

    fun syncUri(uri: Uri, account: Account = PimSyncAccount.account()): Uri = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, account.name)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, account.type)
        .build()

    /** Calendriers Android du compte PIMSync : identifiant → NAME. */
    fun ourCalendars(context: Context, account: Account = PimSyncAccount.account()): Map<Long, String?> {
        val out = linkedMapOf<Long, String?>()
        context.contentResolver.query(
            Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.NAME),
            "${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.ACCOUNT_TYPE} = ?", arrayOf(account.name, account.type), null
        )?.use { c -> while (c.moveToNext()) out[c.getLong(0)] = c.getString(1) }
        return out
    }

    private fun findNamed(context: Context, name: String, account: Account): Long? =
        ourCalendars(context, account).entries.firstOrNull { it.value == name }?.key

    /** Calendrier Android de l'agenda par défaut, s'il existe sur cet appareil. */
    fun findCalendar(context: Context, account: Account = PimSyncAccount.account()): Long? = findNamed(context, CALENDAR_NAME, account)

    /** Crée l'agenda par défaut « PIMSync » au premier appel. */
    fun ensureCalendar(context: Context, account: Account = PimSyncAccount.account()): Long =
        findCalendar(context, account) ?: ensureNamed(context, CALENDAR_NAME, "PIMSync", CalendarDefs.DEFAULT_COLOR, false, account)

    /**
     * Cible de l'import et du déplacement. Refusée si l'agenda n'est pas modifiable ici : la synchro
     * retirerait les événements avant de les envoyer, et un déplacement aurait déjà supprimé l'original.
     */
    fun importTarget(context: Context): Long {
        check(CalendarSettings.mode(context, CalendarDefs.DEFAULT_ID) == CalendarMode.EDITABLE) {
            "l’agenda « PIMSync » est masqué ou en lecture seule sur ce téléphone. Rends-le modifiable dans Gérer les agendas."
        }
        return ensureCalendar(context)
    }

    /** Des modifications locales de ce calendrier attendent-elles la prochaine synchro ? */
    fun hasPendingChanges(context: Context, calendarId: Long): Boolean = context.contentResolver.query(
        Events.CONTENT_URI, arrayOf(Events._ID), "${Events.CALENDAR_ID} = ? AND ${Events.DIRTY} = 1", arrayOf(calendarId.toString()), null
    )?.use { it.count > 0 } ?: false

    /** Nom affiché dans l'appli Agenda de ce téléphone. Les signes ne vont ni dans le journal ni chez les proches. */
    fun shownName(def: CalendarDef, shared: Boolean): String = def.name + (if (shared) " 👥" else "") + if (def.isPrivate) " 🔒" else ""

    /** Crée ou met à jour un calendrier Android du compte PIMSync (nom affiché, couleur, droits). */
    fun ensureNamed(context: Context, name: String, displayName: String, color: Int, readOnly: Boolean, account: Account = PimSyncAccount.account()): Long {
        val values = ContentValues().apply {
            put(Calendars.CALENDAR_DISPLAY_NAME, displayName)
            put(Calendars.CALENDAR_COLOR, color)
            put(Calendars.CALENDAR_ACCESS_LEVEL, if (readOnly) Calendars.CAL_ACCESS_READ else Calendars.CAL_ACCESS_OWNER)
        }
        findNamed(context, name, account)?.let { id ->
            context.contentResolver.update(syncUri(Calendars.CONTENT_URI, account), values, "${Calendars._ID} = ?", arrayOf(id.toString()))
            return id
        }
        values.apply {
            put(Calendars.ACCOUNT_NAME, account.name)
            put(Calendars.ACCOUNT_TYPE, account.type)
            put(Calendars.NAME, name)
            put(Calendars.OWNER_ACCOUNT, account.name)
            put(Calendars.VISIBLE, 1)
            put(Calendars.SYNC_EVENTS, 1)
            put(Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
            put(Calendars.ALLOWED_REMINDERS, "${Reminders.METHOD_DEFAULT},${Reminders.METHOD_ALERT}")
            put(Calendars.ALLOWED_AVAILABILITY, "${Events.AVAILABILITY_BUSY},${Events.AVAILABILITY_FREE}")
        }
        return context.contentResolver.insert(syncUri(Calendars.CONTENT_URI, account), values)?.lastPathSegment?.toLongOrNull()
            ?: error("Android a refusé la création de l’agenda « $displayName ».")
    }

    /** Supprime un calendrier Android du compte PIMSync et ses événements (le journal n'est pas touché). */
    fun deleteCalendar(context: Context, id: Long, account: Account = PimSyncAccount.account()) {
        context.contentResolver.delete(syncUri(Events.CONTENT_URI, account), "${Events.CALENDAR_ID} = ?", arrayOf(id.toString()))
        context.contentResolver.delete(syncUri(Calendars.CONTENT_URI, account), "${Calendars._ID} = ?", arrayOf(id.toString()))
    }

    /** Calendriers des autres comptes (Google, Samsung, appareil…), pour « Déplacer vers PIMSync ». */
    fun otherCalendars(context: Context): List<CalendarInfo> {
        val out = mutableListOf<CalendarInfo>()
        context.contentResolver.query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE),
            "${Calendars.ACCOUNT_TYPE} IS NULL OR ${Calendars.ACCOUNT_TYPE} NOT IN (?, ?)",
            arrayOf(PimSyncAccount.ACCOUNT_TYPE, PimSyncAccount.COMMON_TYPE), null
        )?.use { c -> while (c.moveToNext()) out += CalendarInfo(c.getLong(0), c.getString(1).orEmpty().ifBlank { "(sans nom)" }, c.getString(2), c.getString(3)) }
        return out.sortedBy { it.name.lowercase() }
    }

    /** Événements principaux (hors exceptions) d'un calendrier : à venir, puis séries en cours, puis passés. */
    fun eventsOf(context: Context, calendarId: Long, now: Long = System.currentTimeMillis()): List<EventRow> {
        val out = mutableListOf<EventRow>()
        context.contentResolver.query(
            Events.CONTENT_URI, arrayOf(Events._ID, Events.TITLE, Events.DTSTART, Events.ALL_DAY, Events.RRULE, Events.LAST_DATE),
            "${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0 AND ${Events.ORIGINAL_ID} IS NULL",
            arrayOf(calendarId.toString()), null
        )?.use { c ->
            while (c.moveToNext()) out += EventRow(c.getLong(0), c.getString(1).orEmpty().ifBlank { "(sans titre)" },
                c.getLong(2), c.getInt(3) != 0, !c.getString(4).isNullOrBlank(), if (c.isNull(5)) null else c.getLong(5))
        }
        return sortForMove(out, now)
    }

    /** Le plus proche d'abord : ce qu'on déplace est rarement ancien. Une journée entière compte jusqu'à sa fin. */
    fun sortForMove(events: List<EventRow>, now: Long): List<EventRow> {
        fun upcoming(event: EventRow) = event.start + (if (event.allDay) DAY else 0L) >= now
        fun running(event: EventRow) = event.recurring && (event.last == null || event.last >= now)
        val (next, started) = events.partition(::upcoming)
        val (series, past) = started.partition(::running)
        return next.sortedBy { it.start } + series.sortedBy { it.title.lowercase() } + past.sortedByDescending { it.start }
    }

    /** Agendas PIMSync où l'on peut ajouter un événement sur ce téléphone, celui d'origine d'abord. */
    fun moveTargets(context: Context): List<CalendarInfo> {
        val account = PimSyncAccount.account()
        val out = mutableListOf<Pair<String, CalendarInfo>>()
        context.contentResolver.query(
            Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.NAME, Calendars.CALENDAR_DISPLAY_NAME),
            "${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.ACCOUNT_TYPE} = ?", arrayOf(account.name, account.type), null
        )?.use { c ->
            while (c.moveToNext()) {
                val defId = defIdOf(c.getString(1)) ?: continue
                if (CalendarSettings.mode(context, defId) == CalendarMode.EDITABLE)
                    out += defId to CalendarInfo(c.getLong(0), c.getString(2).orEmpty().ifBlank { "(sans nom)" }, account.name, account.type)
            }
        }
        return out.sortedWith(compareBy({ it.first != CalendarDefs.DEFAULT_ID }, { it.second.name.lowercase() })).map { it.second }
    }

    /** Identifiants des événements principaux, de tous les calendriers ou du seul calendrier PIMSync. */
    fun masterIds(context: Context, pimSyncOnly: Boolean): List<Long> {
        val calendars = if (pimSyncOnly) ourCalendars(context).filterValues { defIdOf(it) != null }.keys else null
        if (calendars != null && calendars.isEmpty()) return emptyList()
        val ids = mutableListOf<Long>()
        context.contentResolver.query(
            Events.CONTENT_URI, arrayOf(Events._ID),
            "${Events.DELETED} = 0 AND ${Events.ORIGINAL_ID} IS NULL" +
                if (calendars != null) " AND ${Events.CALENDAR_ID} IN (${calendars.joinToString(",")})" else "",
            null, null
        )?.use { c -> while (c.moveToNext()) ids += c.getLong(0) }
        return ids
    }

    private val EVENT_COLUMNS = arrayOf(
        Events._ID, Events.TITLE, Events.EVENT_LOCATION, Events.DESCRIPTION, Events.DTSTART, Events.DTEND,
        Events.DURATION, Events.ALL_DAY, Events.EVENT_TIMEZONE, Events.RRULE, Events.EXDATE, Events.AVAILABILITY,
        Events.STATUS, Events.UID_2445, Events.ORIGINAL_INSTANCE_TIME
    )

    private fun Cursor.toEvent(reminders: List<Int>): PimEvent {
        val allDay = getInt(7) != 0
        val start = getLong(4)
        val zone = if (allDay) "UTC" else (getString(8)?.let(ICalendarCodec::zoneOrNull) ?: TimeZone.getDefault().id)
        val end = if (!isNull(5) && getLong(5) > 0) getLong(5)
        else getString(6)?.let(ICalendarCodec::duration)?.let { start + it } ?: (start + if (allDay) DAY else 0L)
        val status = when (if (isNull(12)) -1 else getInt(12)) {
            Events.STATUS_TENTATIVE -> "TENTATIVE"
            Events.STATUS_CONFIRMED -> "CONFIRMED"
            Events.STATUS_CANCELED -> "CANCELLED"
            else -> ""
        }
        return PimEvent(
            uid = getString(13).orEmpty(), title = getString(1).orEmpty(), location = getString(2).orEmpty(),
            description = getString(3).orEmpty(),
            startMillis = if (allDay) ICalendarCodec.utcMidnight(start, "UTC") else start,
            endMillis = maxOf(end, start), allDay = allDay, timeZone = zone,
            rrule = getString(9).orEmpty(), exdates = parseAndroidDates(getString(10)), reminders = reminders,
            free = !isNull(11) && getInt(11) == Events.AVAILABILITY_FREE, status = status,
            recurrenceId = if (isNull(14)) null else getLong(14)
        )
    }

    private fun reminders(context: Context, eventId: Long): List<Int> {
        val out = mutableListOf<Int>()
        context.contentResolver.query(
            Reminders.CONTENT_URI, arrayOf(Reminders.MINUTES), "${Reminders.EVENT_ID} = ?", arrayOf(eventId.toString()), null
        )?.use { c -> while (c.moveToNext()) out += maxOf(0, c.getInt(0)) }
        return out
    }

    /** Lit un événement et ses exceptions, quel que soit le calendrier. */
    fun readSeries(context: Context, masterId: Long): PimEventSeries {
        val resolver = context.contentResolver
        val master = resolver.query(Events.CONTENT_URI, EVENT_COLUMNS, "${Events._ID} = ?", arrayOf(masterId.toString()), null)
            ?.use { if (it.moveToFirst()) it.toEvent(reminders(context, masterId)) else null }
            ?: error("Événement $masterId introuvable")
        val exceptions = mutableListOf<PimEvent>()
        resolver.query(Events.CONTENT_URI, EVENT_COLUMNS, "${Events.ORIGINAL_ID} = ? AND ${Events.DELETED} = 0", arrayOf(masterId.toString()), null)
            ?.use { c -> while (c.moveToNext()) exceptions += c.toEvent(reminders(context, c.getLong(0))) }
        return PimEventSeries(master.copy(recurrenceId = null), exceptions.filter { it.recurrenceId != null })
    }

    /**
     * Écrit une série dans le calendrier PIMSync. [masterId] nul : nouvel événement.
     * [objectId] et [version] nuls : création locale (import), marquée « à envoyer » pour le prochain sync.
     * Renvoie l'identifiant Android de l'événement principal.
     */
    fun writeSeries(context: Context, calendarId: Long, masterId: Long?, series: PimEventSeries, objectId: String?, version: String?,
        account: Account = PimSyncAccount.account()): Long {
        val dirty = if (objectId == null) 1 else 0
        val ops = arrayListOf<ContentProviderOperation>()
        val eventsUri = syncUri(Events.CONTENT_URI, account)
        val remindersUri = syncUri(Reminders.CONTENT_URI, account)
        val master = series.master
        fun values(e: PimEvent, exception: Boolean): ContentValues = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.TITLE, e.title)
            put(Events.EVENT_LOCATION, e.location)
            put(Events.DESCRIPTION, e.description)
            val start = if (e.allDay) ICalendarCodec.utcMidnight(e.startMillis, "UTC") else e.startMillis
            var end = if (e.allDay) ICalendarCodec.utcMidnight(e.endMillis, "UTC") else e.endMillis
            if (e.allDay && end <= start) end = start + DAY
            if (end < start) end = start
            put(Events.DTSTART, start)
            put(Events.ALL_DAY, if (e.allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, if (e.allDay) "UTC" else e.timeZone.ifBlank { TimeZone.getDefault().id })
            if (!exception && e.rrule.isNotBlank()) {
                // Android exige DURATION (et pas DTEND) pour un événement répétitif.
                put(Events.DTEND, null as Long?)
                put(Events.DURATION, if (e.allDay) "P${maxOf(1L, (end - start) / DAY)}D" else "P${(end - start) / 1000L}S")
                put(Events.RRULE, e.rrule)
                put(Events.EXDATE, formatAndroidDates(e.exdates, e.allDay))
            } else {
                put(Events.DTEND, end)
                put(Events.DURATION, null as String?)
                put(Events.RRULE, null as String?)
                put(Events.EXDATE, null as String?)
            }
            put(Events.AVAILABILITY, if (e.free) Events.AVAILABILITY_FREE else Events.AVAILABILITY_BUSY)
            when (e.status) {
                "TENTATIVE" -> put(Events.STATUS, Events.STATUS_TENTATIVE)
                "CANCELLED" -> put(Events.STATUS, Events.STATUS_CANCELED)
                "CONFIRMED" -> put(Events.STATUS, Events.STATUS_CONFIRMED)
                else -> put(Events.STATUS, null as Int?)
            }
            put(Events.HAS_ALARM, if (e.reminders.isEmpty()) 0 else 1)
            put(Events.UID_2445, master.uid.ifBlank { objectId })
            put(Events.DIRTY, dirty)
            if (exception) {
                put(Events.ORIGINAL_INSTANCE_TIME, e.recurrenceId)
                put(Events.ORIGINAL_ALL_DAY, if (master.allDay) 1 else 0)
                put(Events.ORIGINAL_SYNC_ID, objectId)
            } else {
                put(Events._SYNC_ID, objectId)
                put(Events.SYNC_DATA1, version)
            }
        }
        fun addReminders(e: PimEvent, eventIndex: Int?, eventId: Long?) {
            e.reminders.distinct().forEach { minutes ->
                val b = ContentProviderOperation.newInsert(remindersUri)
                    .withValue(Reminders.MINUTES, minutes).withValue(Reminders.METHOD, Reminders.METHOD_ALERT)
                if (eventIndex != null) b.withValueBackReference(Reminders.EVENT_ID, eventIndex) else b.withValue(Reminders.EVENT_ID, eventId)
                ops += b.build()
            }
        }
        val masterIndex: Int?
        if (masterId == null) {
            masterIndex = 0
            ops += ContentProviderOperation.newInsert(eventsUri).withValues(values(master, false)).build()
            addReminders(master, 0, null)
        } else {
            masterIndex = null
            ops += ContentProviderOperation.newDelete(eventsUri).withSelection("${Events.ORIGINAL_ID} = ?", arrayOf(masterId.toString())).build()
            ops += ContentProviderOperation.newDelete(remindersUri).withSelection("${Reminders.EVENT_ID} = ?", arrayOf(masterId.toString())).build()
            ops += ContentProviderOperation.newUpdate(eventsUri).withSelection("${Events._ID} = ?", arrayOf(masterId.toString()))
                .withValues(values(master, false)).build()
            addReminders(master, null, masterId)
        }
        for (exception in series.exceptions) {
            if (exception.recurrenceId == null) continue
            val index = ops.size
            val b = ContentProviderOperation.newInsert(eventsUri).withValues(values(exception, true))
            if (masterIndex != null) b.withValueBackReference(Events.ORIGINAL_ID, masterIndex) else b.withValue(Events.ORIGINAL_ID, masterId)
            ops += b.build()
            addReminders(exception, index, null)
        }
        val results = context.contentResolver.applyBatch(CalendarContract.AUTHORITY, ops)
        return masterId ?: results[0].uri?.lastPathSegment?.toLongOrNull() ?: error("Insertion de l’événement refusée")
    }

    /** Supprime pour de bon un événement PIMSync et ses exceptions (appel en tant que synchroniseur). */
    fun deleteSeries(context: Context, masterId: Long, account: Account = PimSyncAccount.account()) {
        val uri = syncUri(Events.CONTENT_URI, account)
        context.contentResolver.delete(uri, "${Events.ORIGINAL_ID} = ?", arrayOf(masterId.toString()))
        context.contentResolver.delete(uri, "${Events._ID} = ?", arrayOf(masterId.toString()))
    }

    /** Format EXDATE d'Android : dates UTC séparées par des virgules, éventuellement précédées de « fuseau; ». */
    fun parseAndroidDates(value: String?): List<Long> {
        if (value.isNullOrBlank()) return emptyList()
        return value.split('\n').flatMap { line ->
            val zone = line.substringBefore(';', "").takeIf { line.contains(';') }?.let(ICalendarCodec::zoneOrNull) ?: "UTC"
            line.substringAfter(';').split(',').mapNotNull { raw ->
                raw.trim().takeIf(String::isNotEmpty)?.let { ICalendarCodec.parseDateValue(it, zone) }
            }
        }.distinct()
    }

    fun formatAndroidDates(dates: List<Long>, allDay: Boolean): String? =
        dates.distinct().sorted().takeIf { it.isNotEmpty() }?.joinToString(",") {
            if (allDay) ICalendarCodec.format(it, "yyyyMMdd", "UTC") else ICalendarCodec.format(it, "yyyyMMdd'T'HHmmss'Z'", "UTC")
        }

    fun requestSync() {
        Busy.syncRequested(CalendarContract.AUTHORITY)
        android.content.ContentResolver.requestSync(PimSyncAccount.account(), CalendarContract.AUTHORITY, android.os.Bundle().apply {
            putBoolean(android.content.ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(android.content.ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        })
    }
}
