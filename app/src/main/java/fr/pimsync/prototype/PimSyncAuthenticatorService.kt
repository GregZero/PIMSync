package fr.pimsync.prototype

import android.app.Service
import android.content.Intent
import android.os.IBinder

open class PimSyncAuthenticatorService : Service() {
    private val authenticator by lazy { PimSyncAuthenticator(this) }

    override fun onBind(intent: Intent?): IBinder = authenticator.iBinder
}

/** Le même, déclaré pour le type de compte de Commun : Android en veut un par type. */
class PimSyncCommonAuthenticatorService : PimSyncAuthenticatorService()
