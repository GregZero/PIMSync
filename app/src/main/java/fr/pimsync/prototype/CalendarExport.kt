package fr.pimsync.prototype

import android.content.Context
import android.net.Uri
import java.io.OutputStream

/**
 * Export de l'agenda en un seul fichier .ics : calendrier PIMSync seul, ou tous les calendriers
 * (Google, Samsung…) en lecture seule, au choix. Sert à l'export manuel ;
 * la sauvegarde ([Backup]) range chaque autre agenda à part.
 */
object CalendarExport {
    const val PREFERENCE_ALL_CALENDARS = "export_ics_all_calendars" // vrai par défaut, comme pour les contacts
    const val PREFERENCE_LAST_TIME = "export_ics_last_time"
    const val PREFERENCE_LAST_RESULT = "export_ics_last_result"

    fun allCalendars(context: Context): Boolean =
        context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).getBoolean(PREFERENCE_ALL_CALENDARS, true)

    fun scopeLabel(context: Context): String = if (allCalendars(context)) "tous les agendas" else "agenda PIMSync seul"

    /** Bloquant. Renvoie le nombre d'événements (séries) écrits. */
    fun exportAll(context: Context, out: OutputStream, all: Boolean = allCalendars(context)): Int {
        val series = PimSyncCalendar.masterIds(context, pimSyncOnly = !all)
            .mapNotNull { runCatching { PimSyncCalendar.readSeries(context, it) }.getOrNull() }
        out.bufferedWriter(Charsets.UTF_8).use { it.write(ICalendarCodec.encodeCalendar(series)) }
        return series.size
    }

    fun exportTo(context: Context, uri: Uri): String {
        val count = context.contentResolver.openOutputStream(uri, "wt")?.use { exportAll(context, it) }
            ?: error("Ouverture du fichier refusée")
        return remember(context, "$count événement(s) exporté(s) (${scopeLabel(context)}).")
    }

    private fun remember(context: Context, message: String): String {
        context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).edit()
            .putLong(PREFERENCE_LAST_TIME, System.currentTimeMillis())
            .putString(PREFERENCE_LAST_RESULT, message)
            .apply()
        return message
    }
}
