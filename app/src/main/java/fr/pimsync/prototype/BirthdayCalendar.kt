package fr.pimsync.prototype

import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract.Events
import android.provider.ContactsContract
import java.util.Calendar
import java.util.TimeZone

/**
 * Agenda « Anniversaires » en lecture seule, recalculé sur chaque appareil à partir des dates de naissance
 * de tous les contacts (PIMSync, Google, SIM…, en lecture seule). Il n'est pas inscrit au journal :
 * les contacts le sont déjà, chaque téléphone obtient donc le même agenda.
 */
object BirthdayCalendar {
    data class Birthday(val year: Int?, val month: Int, val day: Int)

    /** « 1980-05-17 », « --05-17 », « 19800517 », « --0517 », « 1980-05-17T00:00:00Z »… ; null si illisible. */
    fun parse(value: String): Birthday? {
        val v = value.trim().substringBefore('T')
        val m = Regex("(\\d{4}|--)-?(\\d{2})-?(\\d{2})").matchEntire(v) ?: return null
        val month = m.groupValues[2].toInt()
        val day = m.groupValues[3].toInt()
        if (month !in 1..12 || day !in 1..31) return null
        val year = m.groupValues[1].toIntOrNull()?.takeIf { it in 1800..2200 }
        return Birthday(year, month, day)
    }

    /** Minuit UTC de la première occurrence (année de naissance, ou 2000 si inconnue : année bissextile). */
    fun startMillis(b: Birthday): Long = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear(); set(b.year ?: 2000, b.month - 1, b.day)
    }.timeInMillis

    /** Met l'agenda à jour (ou le supprime s'il est désactivé). Ne bloque jamais la synchro. */
    fun refresh(context: Context) {
        try {
            val name = PimSyncCalendar.BIRTHDAYS_NAME
            if (!CalendarSettings.birthdays(context) ||
                context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                PimSyncCalendar.ourCalendars(context).filterValues { it == name }.keys.forEach { PimSyncCalendar.deleteCalendar(context, it) }
                return
            }
            val calendarId = PimSyncCalendar.ensureNamed(context, name, "Anniversaires", 0xFFE8892B.toInt(), readOnly = true)
            val wanted = linkedMapOf<String, Pair<String, Birthday>>()
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.DISPLAY_NAME, ContactsContract.CommonDataKinds.Event.START_DATE),
                "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.CommonDataKinds.Event.TYPE} = ?",
                arrayOf(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY.toString()),
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    val birthday = parse(c.getString(2).orEmpty()) ?: continue
                    // Un seul anniversaire par personne, même si plusieurs comptes ont la date.
                    wanted.getOrPut("bday-${c.getLong(0)}") { c.getString(1).orEmpty().ifBlank { "?" } to birthday }
                }
            }
            val uri = PimSyncCalendar.syncUri(Events.CONTENT_URI)
            val existing = mutableMapOf<String, Triple<Long, String, Long>>()
            context.contentResolver.query(uri, arrayOf(Events._ID, Events._SYNC_ID, Events.TITLE, Events.DTSTART),
                "${Events.CALENDAR_ID} = ?", arrayOf(calendarId.toString()), null
            )?.use { c -> while (c.moveToNext()) existing[c.getString(1).orEmpty()] = Triple(c.getLong(0), c.getString(2).orEmpty(), c.getLong(3)) }
            for ((syncId, entry) in wanted) {
                val (person, birthday) = entry
                val title = "Anniversaire de $person"
                val start = startMillis(birthday)
                val values = ContentValues().apply {
                    put(Events.CALENDAR_ID, calendarId)
                    put(Events._SYNC_ID, syncId)
                    put(Events.TITLE, title)
                    put(Events.DESCRIPTION, birthday.year?.let { "Né(e) en $it" } ?: "")
                    put(Events.DTSTART, start)
                    put(Events.DURATION, "P1D")
                    put(Events.ALL_DAY, 1)
                    put(Events.EVENT_TIMEZONE, "UTC")
                    put(Events.RRULE, "FREQ=YEARLY")
                    put(Events.AVAILABILITY, Events.AVAILABILITY_FREE)
                    put(Events.DIRTY, 0)
                }
                val old = existing.remove(syncId)
                when {
                    old == null -> context.contentResolver.insert(uri, values)
                    old.second != title || old.third != start ->
                        context.contentResolver.update(uri, values, "${Events._ID} = ?", arrayOf(old.first.toString()))
                }
            }
            existing.values.forEach { context.contentResolver.delete(uri, "${Events._ID} = ?", arrayOf(it.first.toString())) }
        } catch (error: Exception) {
            android.util.Log.w("PimSyncBirthdays", "Agenda des anniversaires non mis à jour", error)
        }
    }
}
