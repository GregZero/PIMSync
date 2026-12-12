package fr.pimsync.prototype

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Au redémarrage du téléphone, relance la synchro sans ouvrir l'appli : Android conserve la synchro
 * périodique, mais elle peut attendre jusqu'à son prochain créneau ; on en demande une tout de suite.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val preferences = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)
        if (preferences.getBoolean(PimSyncCalendar.PREFERENCE_ENABLED, false)) {
            PimSyncSchedule.enableCalendarPeriodic()
            PimSyncCalendar.requestSync()
        }
        if (!preferences.getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)) return
        PimSyncSchedule.enablePeriodic()
        PimSyncSchedule.requestNow()
    }
}
