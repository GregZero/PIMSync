package fr.pimsync.prototype

import android.app.Service
import android.content.Intent
import android.os.IBinder

open class PimSyncContactsSyncService : Service() {
    private val syncAdapter by lazy { PimSyncContactsSyncAdapter(this) }

    override fun onBind(intent: Intent?): IBinder = syncAdapter.syncAdapterBinder
}

/** Le même, déclaré pour le type de compte de Commun : Android en veut un par type. */
class PimSyncCommonContactsSyncService : PimSyncContactsSyncService()
