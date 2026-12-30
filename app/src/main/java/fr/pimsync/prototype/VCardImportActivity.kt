package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Reçoit un ou plusieurs fichiers .vcf partagés depuis une autre application (Contacts → Partager → PIMSync)
 * et, après confirmation, ajoute les fiches au compte PIMSync.
 */
class VCardImportActivity : Activity() {
    private val dialogTheme = android.R.style.Theme_Material_Light_Dialog_Alert

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ContactImport.ready(this)) {
            finishWith(ContactImport.notReadyMessage)
            return
        }
        val sources = sharedUris(intent)
        val inlineText = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.contains("BEGIN:VCARD", ignoreCase = true) }
        Busy.thread("pimsync-vcf-read", "Lecture du fichier…") {
            val result = runCatching {
                val texts = sources.map { uri ->
                    contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                } + listOfNotNull(inlineText)
                texts.flatMap(VCardFileImport::parse)
            }
            runOnUiThread {
                result.onSuccess(::confirm).onFailure { finishWith("Fichier vCard illisible : ${it.message ?: it.javaClass.simpleName}") }
            }
        }
    }

    private fun confirm(cards: List<PimContactCard>) {
        if (cards.isEmpty()) {
            finishWith("Aucun contact trouvé dans ce partage.")
            return
        }
        val preview = cards.take(8).joinToString("\n") { "• ${it.displayName}" } +
            if (cards.size > 8) "\n… et ${cards.size - 8} autre(s)" else ""
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Ajouter ${cards.size} contact(s) à PIMSync ?")
            .setMessage(preview)
            .setNegativeButton("Annuler") { _, _ -> finish() }
            .setPositiveButton("Ajouter") { _, _ -> import(cards) }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun import(cards: List<PimContactCard>) {
        Busy.thread("pimsync-vcf-import", "Import en cours…") {
            val adapter = PimSyncContactsSyncAdapter(applicationContext)
            var added = 0
            var lastError: String? = null
            cards.forEach { card ->
                try {
                    adapter.insertLocalContact(card)
                    added++
                } catch (error: Exception) {
                    lastError = error.message ?: error.javaClass.simpleName
                }
            }
            if (added > 0) PimSyncSchedule.requestNow()
            val message = "$added contact(s) ajouté(s) à PIMSync." +
                (lastError?.let { " ${cards.size - added} échec(s) : $it" } ?: "")
            runOnUiThread { finishWith(message) }
        }
    }

    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(streamExtra(intent))
        Intent.ACTION_SEND_MULTIPLE -> streamListExtra(intent)
        Intent.ACTION_VIEW -> listOfNotNull(intent.data)
        else -> emptyList()
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamListExtra(intent: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()

    private fun finishWith(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }
}
