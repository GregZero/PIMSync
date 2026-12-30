package fr.pimsync.prototype

import android.content.ContentResolver
import android.content.Context
import android.os.Bundle
import android.provider.CalendarContract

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
}
