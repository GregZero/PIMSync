package fr.pimsync.prototype

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.widget.Toast

/**
 * Copie ou déplace vers le compte PIMSync des contacts d'un autre compte (Google, carte SIM, téléphone…).
 * L'appli Contacts ne propose pas les comptes tiers comme destination de « Déplacer », d'où cet écran.
 * Les fiches copiées sont créées comme des modifications locales : le sync suivant les inscrit au journal.
 */
class ContactImportUi(private val activity: Activity) {
    private data class SourceContact(val rawContactId: Long, val name: String)
    private data class SourceAccount(val name: String?, val type: String?, val contacts: List<SourceContact>) {
        val label: String
            get() = when {
                type == null -> "Téléphone"
                type.contains("sim", ignoreCase = true) -> "Carte SIM" + (name?.let { " ($it)" } ?: "")
                type == "com.google" -> "Google — $name"
                else -> "${name ?: type} ($type)"
            }
    }

    fun show() {
        if (!ContactImport.ready(activity)) {
            toast(ContactImport.notReadyMessage)
            return
        }
        background({ loadAccounts() }) { accounts ->
            if (accounts.isEmpty()) {
                toast("Aucun contact trouvé dans les autres comptes.")
                return@background
            }
            AlertDialog.Builder(activity)
                .setTitle("Importer depuis quel compte ?")
                .setItems(accounts.map { "${it.label} — ${it.contacts.size} contact(s)" }.toTypedArray()) { _, which ->
                    chooseContacts(accounts[which])
                }
                .setNegativeButton("Annuler", null)
                .show()
        }
    }

    private fun loadAccounts(): List<SourceAccount> {
        val rows = mutableListOf<Triple<String?, String?, SourceContact>>()
        activity.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(
                ContactsContract.RawContacts._ID,
                ContactsContract.RawContacts.ACCOUNT_NAME,
                ContactsContract.RawContacts.ACCOUNT_TYPE,
                ContactsContract.RawContacts.DISPLAY_NAME_PRIMARY
            ),
            "${ContactsContract.RawContacts.DELETED} = 0 AND (${ContactsContract.RawContacts.ACCOUNT_TYPE} IS NULL OR " +
                "${ContactsContract.RawContacts.ACCOUNT_TYPE} != ?)",
            arrayOf(PimSyncAccount.ACCOUNT_TYPE),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(3).orEmpty().ifBlank { "(sans nom)" }
                rows += Triple(cursor.getString(1), cursor.getString(2), SourceContact(cursor.getLong(0), name))
            }
        }
        return rows.groupBy { it.first to it.second }
            .map { (account, contacts) ->
                SourceAccount(account.first, account.second, contacts.map { it.third }.sortedBy { it.name.lowercase() })
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun chooseContacts(account: SourceAccount) {
        val checked = BooleanArray(account.contacts.size)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(account.label)
            .setMultiChoiceItems(account.contacts.map { it.name }.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setNeutralButton("Tout cocher", null)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Suivant") { _, _ ->
                val selected = account.contacts.filterIndexed { index, _ -> checked[index] }
                if (selected.isEmpty()) toast("Aucun contact coché.") else chooseMode(account, selected)
            }
            .show()
        // Le bouton neutre coche tout sans fermer la fenêtre.
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val all = !checked.all { it }
            checked.indices.forEach { index ->
                checked[index] = all
                dialog.listView.setItemChecked(index, all)
            }
        }
    }

    private fun chooseMode(account: SourceAccount, selected: List<SourceContact>) {
        AlertDialog.Builder(activity)
            .setTitle("${selected.size} contact(s) vers PIMSync")
            .setMessage(
                "Copier : les contacts restent aussi dans « ${account.label} ».\n\n" +
                    "Déplacer : une fois copiés dans PIMSync, ils sont supprimés de « ${account.label} » " +
                    "(et de ce compte sur ses autres appareils, s'il se synchronise)."
            )
            .setNegativeButton("Annuler", null)
            .setNeutralButton("Copier") { _, _ -> import(selected, move = false) }
            .setPositiveButton("Déplacer") { _, _ -> import(selected, move = true) }
            .show()
    }

    private fun import(selected: List<SourceContact>, move: Boolean) {
        toast("Import en cours…")
        background({
            val adapter = PimSyncContactsSyncAdapter(activity.applicationContext)
            var copied = 0
            var removed = 0
            val failures = mutableListOf<String>()
            for (contact in selected) {
                try {
                    adapter.insertLocalContact(adapter.readCardForImport(contact.rawContactId))
                    copied++
                } catch (error: Exception) {
                    failures += "${contact.name} : ${error.message ?: error.javaClass.simpleName}"
                    continue
                }
                // On ne supprime l'original qu'une fois la copie enregistrée.
                if (move) {
                    try {
                        val uri = ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, contact.rawContactId)
                        if (activity.contentResolver.delete(uri, null, null) > 0) removed++
                        else failures += "${contact.name} : copié, mais l'original n'a pas pu être supprimé."
                    } catch (error: Exception) {
                        failures += "${contact.name} : copié, mais l'original n'a pas pu être supprimé (${error.message})."
                    }
                }
            }
            if (copied > 0) PimSyncSchedule.requestNow()
            buildString {
                append("$copied contact(s) copié(s) dans PIMSync.")
                if (move) append(" $removed original(aux) supprimé(s).")
                if (copied > 0) append(" Synchronisation lancée : ils partiront vers les autres téléphones.")
                if (failures.isNotEmpty()) append("\n\nProblèmes :\n" + failures.take(10).joinToString("\n"))
            }
        }) { message ->
            AlertDialog.Builder(activity).setTitle("Import terminé").setMessage(message)
                .setPositiveButton("Fermer", null).show()
        }
    }

    private fun <T> background(work: () -> T, done: (T) -> Unit) {
        Thread({
            val result = runCatching(work)
            activity.runOnUiThread {
                result.onSuccess(done).onFailure { toast("Import impossible : ${it.message ?: it.javaClass.simpleName}") }
            }
        }, "pimsync-import").start()
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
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
}
