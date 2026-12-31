package fr.pimsync.prototype

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import java.io.OutputStream

/**
 * Export des contacts en un seul fichier .vcf (vCard 3.0) : compte PIMSync seul, ou tous les comptes
 * (Google, SIM, téléphone…) au choix de l'utilisateur, en lecture seule.
 * [exportAll] sans `images` laisse de côté celles des fiches d'appel, que seul PIMSync sait relire.
 * Les photos sont comprises, réduites à la taille gardée par PIMSync ([ContactPhoto]).
 * Sert à l'export manuel ; la sauvegarde ([Backup]) range chaque compte à part.
 */
object ContactExport {
    const val PREFERENCE_LAST_TIME = "export_last_time"
    const val PREFERENCE_LAST_RESULT = "export_last_result"
    const val PREFERENCE_ALL_ACCOUNTS = "export_all_accounts" // vrai par défaut (choix de Greg, 11 déc. 2026)
    private const val DAY_MILLIS = 24L * 60L * 60L * 1000L

    /** Vrai quand une sauvegarde automatique est activée et que le dernier date d'au moins [periodDays] jours. */
    fun isDue(periodDays: Int, lastMillis: Long, nowMillis: Long): Boolean =
        periodDays > 0 && (lastMillis <= 0L || nowMillis - lastMillis >= periodDays * DAY_MILLIS || nowMillis < lastMillis)

    /** Concatène des fiches déjà encodées en un seul fichier, une vCard après l'autre. */
    fun join(cards: List<String>): String = cards.joinToString("") { if (it.endsWith("\r\n")) it else "$it\r\n" }

    fun allAccounts(context: Context): Boolean =
        context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).getBoolean(PREFERENCE_ALL_ACCOUNTS, true)

    /** Fiche source d'un contact Android : (identifiant de la fiche, contact agrégé, type de compte). */
    data class RawRow(val rawContactId: Long, val contactId: Long, val accountType: String?)

    /**
     * Une seule fiche par personne : Android regroupe sous un même contact les fiches de plusieurs comptes
     * (Google, WhatsApp…). On garde de préférence celle de PIMSync, puis Google, puis les autres.
     */
    fun onePerContact(rows: List<RawRow>): List<Long> =
        rows.groupBy { it.contactId }.values.map { group ->
            group.minWith(compareBy<RawRow>({ rank(it.accountType) }, { it.rawContactId })).rawContactId
        }.sorted()

    private fun rank(type: String?): Int = when {
        type == PimSyncAccount.ACCOUNT_TYPE -> 0
        type == "com.google" -> 1
        type == null -> 2
        type.contains("sim", ignoreCase = true) -> 3
        else -> 4
    }

    /** Écrit les fiches dans [out] (tous les comptes ou PIMSync seul selon le réglage). Bloquant. Renvoie leur nombre. */
    fun exportAll(context: Context, out: OutputStream, all: Boolean = allAccounts(context), images: Boolean = true): Int {
        val account = PimSyncAccount.account()
        val adapter = PimSyncContactsSyncAdapter(context.applicationContext)
        val rows = mutableListOf<RawRow>()
        context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID, ContactsContract.RawContacts.CONTACT_ID, ContactsContract.RawContacts.ACCOUNT_TYPE),
            if (all) "${ContactsContract.RawContacts.DELETED} = 0" else
                "${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND ${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND " +
                    "${ContactsContract.RawContacts.DELETED} = 0",
            if (all) null else arrayOf(account.name, account.type),
            null
        )?.use { cursor -> while (cursor.moveToNext()) rows += RawRow(cursor.getLong(0), cursor.getLong(1), cursor.getString(2)) }
        val ids = onePerContact(rows)
        val cards = ids.map { VCardCodec.encode(adapter.readCardForImport(it).let { card ->
            if (images) card else card.copy(extras = card.extras.filter { row -> row.blob.isEmpty() })
        }) }
        out.bufferedWriter(Charsets.UTF_8).use { it.write(join(cards)) }
        return cards.size
    }

    /** Export manuel vers un fichier choisi par l'utilisateur. */
    fun exportTo(context: Context, uri: Uri): String {
        val count = context.contentResolver.openOutputStream(uri, "wt")?.use { exportAll(context, it) }
            ?: error("Ouverture du fichier refusée")
        return remember(context, "$count contact(s) exporté(s) (${scopeLabel(context)}).")
    }

    fun scopeLabel(context: Context): String = if (allAccounts(context)) "tous les comptes" else "compte PIMSync seul"

    private fun remember(context: Context, message: String): String {
        context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).edit()
            .putLong(PREFERENCE_LAST_TIME, System.currentTimeMillis())
            .putString(PREFERENCE_LAST_RESULT, message)
            .apply()
        return message
    }
}
