package fr.pimsync.prototype

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/** Modification d'un contact reçu que la synchro n'a pas gardée. [from] : personne qui le partage. */
data class LostEdit(val sharedId: String, val name: String, val from: String, val reason: Reason) {
    enum class Reason { READ_ONLY, PASSWORD, DELETED, NOTE, OTHER }

    val title get() = when (reason) {
        Reason.DELETED -> "$name : suppression annulée"
        Reason.NOTE -> "$name : note non gardée"
        else -> "$name : modification annulée"
    }
    val detail get() = when (reason) {
        Reason.READ_ONLY -> "$from partage ce contact en lecture seule."
        Reason.PASSWORD -> "Pour le modifier, touche ici et saisis le mot de passe de modification donné par $from, puis recommence."
        Reason.DELETED -> "Ce contact est partagé par $from. Il disparaîtra quand son partage s’arrêtera."
        Reason.NOTE -> "$from partage ce contact sans sa note."
        Reason.OTHER -> "La fiche partagée par $from a changé entre-temps. Recommence ta modification."
    }
}

/** Prévient, sur le téléphone du proche, que sa modification n'a pas été gardée. Un échec n'arrête jamais la synchro. */
object LostEditNotifier {
    private const val CHANNEL_ID = "pimsync-lost-edits"
    private const val NOTIFICATION_ID = 4102
    private const val MAX = 3

    fun show(context: Context, lost: List<LostEdit>) {
        if (lost.isEmpty()) return
        runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!ConflictNotifier.canNotify(context, manager)) return
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Modifications annulées", NotificationManager.IMPORTANCE_DEFAULT))
            // Une notification par contact, pour qu'une nouvelle n'efface pas une autre pas encore lue.
            if (lost.size <= MAX) lost.forEach { post(context, manager, it.sharedId, it.title, it.detail) }
            else post(context, manager, "several", "${lost.size} modifications annulées", lost.joinToString("\n") { "${it.title}. ${it.detail}" })
        }.onFailure { Log.w("PimSyncCommun", "Notification impossible", it) }
    }

    @Suppress("DEPRECATION")
    private fun post(context: Context, manager: NotificationManager, tag: String, title: String, text: String) {
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID, Intent(context, SharedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL_ID) else Notification.Builder(context)
        manager.notify(tag, NOTIFICATION_ID, builder.setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
    }
}
