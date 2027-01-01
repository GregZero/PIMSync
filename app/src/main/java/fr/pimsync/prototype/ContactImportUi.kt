package fr.pimsync.prototype

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.widget.Toast

/**
 * Copie ou déplace vers le compte PIMSync des contacts d'un autre compte (Google, carte SIM, téléphone…).
 * L'écran de sélection est [ContactMoveActivity] ; cette classe lit les comptes et fait la copie.
 * L'appli Contacts ne propose pas les comptes tiers comme destination de « Déplacer », d'où cet écran.
 * Les fiches copiées sont créées comme des modifications locales : le sync suivant les inscrit au journal.
 */
class ContactImportUi(private val context: Context) {
    data class SourceContact(val rawContactId: Long, val name: String)
    data class SourceAccount(val name: String?, val type: String?, val contacts: List<SourceContact>, val isApp: Boolean = false) {
        val label: String
            get() = when {
                type == null -> "Téléphone"
                AppAccounts.nameOf(type) != null -> AppAccounts.nameOf(type)!!
                type.contains("sim", ignoreCase = true) -> "Carte SIM" + (name?.let { " ($it)" } ?: "")
                type == "com.google" -> "Google — $name"
                else -> "${name ?: type} ($type)"
            }

        /** Nom court pour les puces de l'écran « Déplacer ». */
        val shortLabel: String
            get() = when {
                type == null -> "Téléphone"
                AppAccounts.nameOf(type) != null -> AppAccounts.nameOf(type)!!
                type.contains("sim", ignoreCase = true) -> "SIM"
                type == "com.google" -> "Google" + (name?.substringBefore('@')?.let { " ($it)" } ?: "")
                else -> name ?: type
            }
    }

    /** Ouvre l'écran plein « Déplacer vers PIMSync ». */
    fun show() {
        if (!ContactImport.ready(context)) {
            toast(ContactImport.notReadyMessage)
            return
        }
        context.startActivity(android.content.Intent(context, ContactMoveActivity::class.java))
    }

    /** Lit les comptes autres que PIMSync et leurs fiches. À appeler hors du fil principal. */
    fun loadAccounts(): List<SourceAccount> {
        val rows = mutableListOf<Triple<String?, String?, SourceContact>>()
        context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(
                ContactsContract.RawContacts._ID,
                ContactsContract.RawContacts.ACCOUNT_NAME,
                ContactsContract.RawContacts.ACCOUNT_TYPE,
                ContactsContract.RawContacts.DISPLAY_NAME_PRIMARY
            ),
            "${ContactsContract.RawContacts.DELETED} = 0 AND (${ContactsContract.RawContacts.ACCOUNT_TYPE} IS NULL OR " +
                "${ContactsContract.RawContacts.ACCOUNT_TYPE} NOT IN (?, ?))",
            arrayOf(PimSyncAccount.ACCOUNT_TYPE, PimSyncAccount.COMMON_TYPE),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(3).orEmpty().ifBlank { "(sans nom)" }
                rows += Triple(cursor.getString(1), cursor.getString(2), SourceContact(cursor.getLong(0), name))
            }
        }
        val privateTypes = privateMimeTypes()
        return rows.groupBy { it.first to it.second }
            .map { (account, contacts) ->
                SourceAccount(
                    account.first, account.second, contacts.map { it.third }.sortedBy { it.name.lowercase() },
                    AppAccounts.isApp(account.second, privateTypes[account.second].orEmpty())
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    /** Types de lignes propres aux applications, par type de compte. Sans réponse, seules les applications connues sont reconnues. */
    private fun privateMimeTypes(): Map<String?, Set<String>> = runCatching {
        val found = mutableMapOf<String?, MutableSet<String>>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts.ACCOUNT_TYPE, ContactsContract.Data.MIMETYPE),
            "${ContactsContract.Data.MIMETYPE} LIKE ?", arrayOf(AppAccounts.PRIVATE_PREFIX + "%"), null
        )?.use { while (it.moveToNext()) found.getOrPut(it.getString(0)) { mutableSetOf() } += it.getString(1).orEmpty() }
        found
    }.getOrDefault(emptyMap())

    /**
     * Copie les fiches dans PIMSync ; avec [move], supprime l'original une fois la copie enregistrée.
     * Bloquant : à appeler hors du fil principal. Renvoie le compte-rendu à afficher.
     */
    fun importContacts(selected: List<SourceContact>, move: Boolean): String {
        val adapter = PimSyncContactsSyncAdapter(context.applicationContext)
        var copied = 0
        var removed = 0
        val failures = mutableListOf<String>()
        val keptOriginals = mutableListOf<String>()
        for (contact in selected) {
            val missing = try {
                val source = adapter.readForMove(contact.rawContactId)
                val copyId = adapter.insertLocalContact(source.card, source.phoneOnly)
                copied++
                // Relue dans Contacts : seule la copie réellement enregistrée compte.
                (source.leftBehind.values + ContactPayload.lost(source.card, adapter.readCardForImport(copyId))).distinct()
            } catch (error: Exception) {
                failures += "${contact.name} : ${error.message ?: error.javaClass.simpleName}"
                continue
            }
            if (missing.isNotEmpty()) {
                keptOriginals += "${contact.name} : ${missing.joinToString(", ")}"
                continue
            }
            // On ne supprime l'original qu'une fois la copie enregistrée et complète.
            if (move) {
                try {
                    val uri = ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, contact.rawContactId)
                    if (context.contentResolver.delete(uri, null, null) > 0) removed++
                    else failures += "${contact.name} : copié, mais l'original n'a pas pu être supprimé."
                } catch (error: Exception) {
                    failures += "${contact.name} : copié, mais l'original n'a pas pu être supprimé (${error.message})."
                }
            }
        }
        if (copied > 0) PimSyncSchedule.requestNow()
        return buildString {
            append("$copied contact(s) copié(s) dans PIMSync.")
            if (move) append(" $removed original(aux) supprimé(s).")
            if (copied > 0) append(" Synchronisation lancée : ils partiront vers les autres téléphones.")
            if (keptOriginals.isNotEmpty()) {
                append("\n\nCopie incomplète" + (if (move) ", original gardé" else "") + " (ce que PIMSync n’a pas pu reprendre) :\n")
                append(keptOriginals.take(10).joinToString("\n"))
                if (keptOriginals.size > 10) append("\n… et ${keptOriginals.size - 10} autre(s).")
            }
            if (failures.isNotEmpty()) append("\n\nProblèmes :\n" + failures.take(10).joinToString("\n"))
        }
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}

/** Conditions communes à l'import depuis un compte et depuis un fichier .vcf. */
object ContactImport {
    const val notReadyMessage =
        "Ouvre d’abord PIMSync, accorde l’accès aux contacts et active le compte PIMSync, puis recommence."

    fun ready(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
            context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)
                .getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)

    /** Sélecteur de fichier .vcf à importer. */
    fun vcfPickerIntent(): android.content.Intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(android.content.Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(android.content.Intent.EXTRA_MIME_TYPES, arrayOf("text/x-vcard", "text/vcard", "text/directory"))
    }

    /** Le fichier choisi passe par le même écran de confirmation que le partage depuis Contacts. */
    fun forwardVcf(context: Context, uri: android.net.Uri) {
        context.startActivity(android.content.Intent(context, VCardImportActivity::class.java).apply {
            action = android.content.Intent.ACTION_SEND
            type = "text/x-vcard"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }
}
