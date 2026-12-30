package fr.pimsync.prototype

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import androidx.documentfile.provider.DocumentFile
import java.io.OutputStream

/**
 * Export des contacts en un seul fichier .vcf (vCard 3.0) : compte PIMSync seul, ou tous les comptes
 * (Google, SIM, téléphone…) au choix de l'utilisateur, en lecture seule.
 * Les photos ne sont pas exportées : le codec ne les gère pas encore.
 * Sauvegarde automatique : fichier « PIMSync-contacts-<appareil>.vcf » réécrit dans un dossier choisi,
 * hors du dossier Syncthing pour que deux téléphones n'écrivent jamais le même fichier.
 */
object ContactExport {
    const val PREFERENCE_AUTO_DAYS = "export_auto_days" // 0 = désactivé
    const val PREFERENCE_AUTO_TREE = "export_auto_tree"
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
    fun exportAll(context: Context, out: OutputStream): Int {
        val account = PimSyncAccount.account()
        val adapter = PimSyncContactsSyncAdapter(context.applicationContext)
        val all = allAccounts(context)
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
        val cards = ids.map { VCardCodec.encode(adapter.readCardForImport(it)) }
        out.bufferedWriter(Charsets.UTF_8).use { it.write(join(cards)) }
        return cards.size
    }

    /** Export manuel vers un fichier choisi par l'utilisateur. */
    fun exportTo(context: Context, uri: Uri): String {
        val count = context.contentResolver.openOutputStream(uri, "wt")?.use { exportAll(context, it) }
            ?: error("Ouverture du fichier refusée")
        return remember(context, "$count contact(s) exporté(s) (${scopeLabel(context)}).")
    }

    /** Appelé après chaque sync réussi ; n'interrompt jamais la synchronisation. */
    fun runIfDue(context: Context) {
        val preferences = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)
        val days = preferences.getInt(PREFERENCE_AUTO_DAYS, 0)
        if (!isDue(days, preferences.getLong(PREFERENCE_LAST_TIME, 0L), System.currentTimeMillis())) return
        try {
            val tree = preferences.getString(PREFERENCE_AUTO_TREE, null)?.let(Uri::parse)
                ?: error("aucun dossier de sauvegarde choisi")
            val folder = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.canWrite() }
                ?: error("dossier de sauvegarde inaccessible")
            val name = "PIMSync-contacts-${DeviceIdentity.current(context, preferences)}.vcf"
            val file = folder.findFile(name) ?: folder.createFile("text/x-vcard", name)
                ?: error("création du fichier impossible")
            val count = context.contentResolver.openOutputStream(file.uri, "wt")?.use { exportAll(context, it) }
                ?: error("ouverture du fichier refusée")
            remember(context, "Sauvegarde automatique : $count contact(s) (${scopeLabel(context)}) dans $name.")
        } catch (error: Exception) {
            // On ne réessaie qu'à la période suivante pour ne pas relancer l'export à chaque sync.
            remember(context, "Sauvegarde automatique impossible : ${error.message ?: error.javaClass.simpleName}")
        }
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
