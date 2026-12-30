package fr.pimsync.prototype

import android.content.ContentResolver
import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import android.provider.CalendarContract
import java.text.DateFormat
import java.util.Date

/** Demande à Android de synchroniser maintenant, ou régulièrement selon la fréquence choisie sur ce téléphone. */
object PimSyncSchedule {
    const val PREFERENCE_PERIOD_MINUTES = "sync_period_minutes"
    /** Android regroupe ou retarde ces synchros, et n'en lance pas à moins de 15 minutes d'écart. */
    private const val DEFAULT_PERIOD_MINUTES = 15
    /** 0 : pas de synchro régulière ; les boutons et les modifications locales en lancent toujours une. */
    const val MANUAL = 0
    val CHOICES = listOf(
        "Toutes les 15 minutes" to 15, "Toutes les 30 minutes" to 30, "Toutes les heures" to 60,
        "Toutes les 6 heures" to 360, "Une fois par jour" to 1440, "Manuelle" to MANUAL
    )

    private fun prefs(context: Context) = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)

    fun periodMinutes(context: Context): Int = prefs(context).getInt(PREFERENCE_PERIOD_MINUTES, DEFAULT_PERIOD_MINUTES)

    fun setPeriodMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(PREFERENCE_PERIOD_MINUTES, minutes).apply()
        applyPeriod(context)
    }

    /** Applique la fréquence aux synchros activées (contacts, agenda). Sans effet si rien n'a changé. */
    fun applyPeriod(context: Context) {
        if (prefs(context).getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)) applyTo(PimSyncAccount.AUTHORITY, context)
        if (prefs(context).getBoolean(PimSyncCalendar.PREFERENCE_ENABLED, false)) applyTo(CalendarContract.AUTHORITY, context)
    }

    private fun applyTo(authority: String, context: Context) {
        val minutes = periodMinutes(context)
        try {
            // Android garde une seule synchro périodique par compte et autorité : la rappeler change sa période.
            if (minutes == MANUAL) ContentResolver.removePeriodicSync(PimSyncAccount.account(), authority, Bundle.EMPTY)
            else ContentResolver.addPeriodicSync(PimSyncAccount.account(), authority, Bundle.EMPTY, minutes * 60L)
        } catch (_: Exception) {
            // Les boutons et les modifications locales lancent toujours une synchronisation.
        }
    }

    fun requestNow() {
        Busy.syncRequested(PimSyncAccount.AUTHORITY)
        ContentResolver.requestSync(PimSyncAccount.account(), PimSyncAccount.AUTHORITY, Bundle().apply {
            putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
        })
    }

    /** Synchro de l'agenda PIMSync, si l'utilisateur l'a activé. */
    fun requestCalendarNow(context: Context) {
        if (prefs(context).getBoolean(PimSyncCalendar.PREFERENCE_ENABLED, false)) PimSyncCalendar.requestSync()
    }

    // --- La synchro automatique tourne-t-elle ? ---

    private fun automaticKey(authority: String) = "sync_automatic_last_$authority"

    /** Note une synchro lancée par Android seul : ni un bouton, ni une modification locale. */
    fun noteRun(context: Context, authority: String, extras: Bundle) {
        val asked = listOf(ContentResolver.SYNC_EXTRAS_MANUAL, ContentResolver.SYNC_EXTRAS_UPLOAD, ContentResolver.SYNC_EXTRAS_INITIALIZE)
        if (asked.none { extras.getBoolean(it, false) }) prefs(context).edit().putLong(automaticKey(authority), System.currentTimeMillis()).apply()
    }

    enum class Fix { NONE, PERIOD, ANDROID_SYNC, BATTERY }

    /** [fix] : le réglage à ouvrir quand on touche la ligne. */
    data class Status(val text: String, val warning: Boolean, val fix: Fix)

    fun status(context: Context, authority: String): Status {
        val minutes = periodMinutes(context)
        val last = prefs(context).getLong(automaticKey(authority), 0L)
        val age = System.currentTimeMillis() - last
        val seen = when {
            last == 0L -> "aucune pour l’instant"
            age < 24L * 60L * 60_000L -> "dernière à " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(last))
            else -> "dernière le " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last))
        }
        val power = context.getSystemService(PowerManager::class.java)
        return when {
            minutes == MANUAL -> Status("Synchro automatique désactivée. Touche pour choisir une fréquence.", false, Fix.PERIOD)
            !ContentResolver.getMasterSyncAutomatically() ->
                Status("Synchro automatique bloquée : elle est coupée dans Android. Touche pour ouvrir le réglage.", true, Fix.ANDROID_SYNC)
            !ContentResolver.getSyncAutomatically(PimSyncAccount.account(), authority) ->
                Status("Synchro automatique bloquée : elle est coupée pour le compte PIMSync. Touche pour ouvrir le réglage.", true, Fix.ANDROID_SYNC)
            power?.isIgnoringBatteryOptimizations(context.packageName) == false ->
                Status("Synchro automatique : $seen. L’économie de batterie peut la retarder, touche pour l’autoriser.", true, Fix.BATTERY)
            power?.isPowerSaveMode == true ->
                Status("Synchro automatique : $seen. L’économiseur d’énergie est actif et peut la retarder.", true, Fix.NONE)
            else -> Status("Synchro automatique : $seen. PIMSync n’a pas besoin de rester ouvert.", false, Fix.NONE)
        }
    }
}
