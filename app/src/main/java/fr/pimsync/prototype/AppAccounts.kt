package fr.pimsync.prototype

/**
 * Comptes de contacts tenus par une application (WhatsApp, Signal, Telegram…) : elle y crée une fiche par numéro
 * connu, pour ses raccourcis. « Déplacer » les masque par défaut.
 */
object AppAccounts {
    private val known = listOf(
        "com.whatsapp.w4b" to "WhatsApp Business",
        "com.whatsapp" to "WhatsApp",
        "org.telegram" to "Telegram",
        "org.thunderdog.challegram" to "Telegram X",
        "org.thoughtcrime.securesms" to "Signal",
        "com.viber" to "Viber",
        "ch.threema" to "Threema",
        "com.skype" to "Skype",
        "com.facebook" to "Facebook",
        "com.tencent.mm" to "WeChat",
        "com.google.android.apps.tachyon" to "Google Meet"
    )

    /** Nom de l'application si elle est connue. */
    fun nameOf(type: String?): String? =
        known.firstOrNull { (prefix, _) -> type == prefix || type?.startsWith("$prefix.") == true }?.second

    /**
     * [mimeTypes] : types des données du compte. Une application inconnue se reconnaît à ses propres lignes, dont
     * le type porte celui de son compte (« vnd.com.exemple.profile » dans le compte « com.exemple »).
     */
    fun isApp(type: String?, mimeTypes: Collection<String> = emptyList()): Boolean = when {
        nameOf(type) != null -> true
        type == null || '.' !in type || type == "com.google" -> false
        else -> mimeTypes.any { it.startsWith("$PRIVATE_PREFIX$type.") }
    }

    /** Début du type des lignes propres à une application. */
    const val PRIVATE_PREFIX = "vnd.android.cursor.item/vnd."
}
