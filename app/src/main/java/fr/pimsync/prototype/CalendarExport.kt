package fr.pimsync.prototype

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.OutputStream

/**
 * Export de l'agenda en un seul fichier .ics : calendrier PIMSync seul, ou tous les calendriers
 * (Google, Samsung…) en lecture seule, au choix. La sauvegarde automatique suit la période et le dossier
 * de l'export .vcf et écrit « PIMSync-agenda-<appareil>.ics ».
 */
object CalendarExport {
    const val PREFERENCE_ALL_CALENDARS = "export_ics_all_calendars" // vrai par défaut, comme pour les contacts
    const val PREFERENCE_LAST_TIME = "export_ics_last_time"
    const val PREFERENCE_LAST_RESULT = "export_ics_last_result"

    fun allCalendars(context: Context): Boolean =
        context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).getBoolean(PREFERENCE_ALL_CALENDARS, true)

    fun scopeLabel(context: Context): String = if (allCalendars(context)) "tous les agendas" else "agenda PIMSync seul"

    /** Bloquant. Renvoie le nombre d'événements (séries) écrits. */
    fun exportAll(context: Context, out: OutputStream): Int {
        val series = PimSyncCalendar.masterIds(context, pimSyncOnly = !allCalendars(context))
            .mapNotNull { runCatching { PimSyncCalendar.readSeries(context, it) }.getOrNull() }
        out.bufferedWriter(Charsets.UTF_8).use { it.write(ICalendarCodec.encodeCalendar(series)) }
        return series.size
    }

    fun exportTo(context: Context, uri: Uri): String {
        val count = context.contentResolver.openOutputStream(uri, "wt")?.use { exportAll(context, it) }
            ?: error("Ouverture du fichier refusée")
        return remember(context, "$count événement(s) exporté(s) (${scopeLabel(context)}).")
    }

    /** Appelé après chaque synchro d'agenda réussie ; n'interrompt jamais la synchronisation. */
    fun runIfDue(context: Context) {
        val preferences = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)
        val days = preferences.getInt(ContactExport.PREFERENCE_AUTO_DAYS, 0)
        if (!ContactExport.isDue(days, preferences.getLong(PREFERENCE_LAST_TIME, 0L), System.currentTimeMillis())) return
        try {
            val tree = preferences.getString(ContactExport.PREFERENCE_AUTO_TREE, null)?.let(Uri::parse)
                ?: error("aucun dossier de sauvegarde choisi")
            val folder = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.canWrite() } ?: error("dossier de sauvegarde inaccessible")
            val name = "PIMSync-agenda-${DeviceIdentity.current(context, preferences)}.ics"
            val file = folder.findFile(name) ?: folder.createFile("text/calendar", name) ?: error("création du fichier impossible")
            val count = context.contentResolver.openOutputStream(file.uri, "wt")?.use { exportAll(context, it) }
                ?: error("ouverture du fichier refusée")
            remember(context, "Sauvegarde automatique : $count événement(s) (${scopeLabel(context)}) dans $name.")
        } catch (error: Exception) {
            remember(context, "Sauvegarde automatique impossible : ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun remember(context: Context, message: String): String {
        context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).edit()
            .putLong(PREFERENCE_LAST_TIME, System.currentTimeMillis())
            .putString(PREFERENCE_LAST_RESULT, message)
            .apply()
        return message
    }
}
