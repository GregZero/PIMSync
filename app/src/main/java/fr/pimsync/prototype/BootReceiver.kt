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
        val enabled = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)
            .getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)
        if (!enabled) return
        PimSyncSchedule.enablePeriodic()
        PimSyncSchedule.requestNow()
    }
}
