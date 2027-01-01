package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import fr.pimsync.prototype.UiKit.actionRow
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.sectionTitle
import fr.pimsync.prototype.UiKit.text
import java.text.DateFormat
import java.util.Date

/** Section « Sauvegarde » de Réglages : période, dossier, mot de passe, sauvegarde immédiate et restauration. */
class BackupUi(private val activity: Activity, private val say: (String) -> Unit, private val changed: () -> Unit) {
    private val preferences = activity.getSharedPreferences("pimsync-prototype", Activity.MODE_PRIVATE)
    private val period = value()
    private val folder = value()
    private val password = value()
    private val last = value()
    /** « Sauvegarder maintenant » sans dossier : on le demande, puis on sauvegarde. */
    private var saveAfterFolder = false

    private fun value(): TextView = activity.text("", 13f, UiKit.MUTED)

    fun addTo(page: LinearLayout) = with(activity) {
        fun row(view: View, top: Int = 8) = page.addView(view, UiKit.matchWidth(dp(top)))
        row(actionRow("Sauvegarde automatique", "", period) { choosePeriod() }, 4)
        row(actionRow("Dossier de sauvegarde", "", folder) { chooseFolder() })
        row(actionRow("Mot de passe (facultatif)", "", password) { choosePassword() })
        row(actionRow("Contenu de la sauvegarde", "Choisir les comptes et agendas à inclure") { chooseContent() })
        row(actionRow("Sauvegarder maintenant", "", last) { saveNow() })
        row(actionRow("Restaurer une sauvegarde", "Choisir une archive PIMSync (.zip)") { pickArchive() })
        page.addView(text(
            "Les ${Backup.KEPT} dernières sauvegardes de cet appareil sont gardées ; renomme une archive pour la garder toujours. Choisis un dossier protégé, hors du dossier Syncthing de PIMSync. " +
                "Sans mot de passe, tout y est lisible, même un agenda privé déverrouillé ici.",
            13f, UiKit.MUTED
        ).apply { setPadding(dp(4), dp(8), dp(4), 0) })
    }

    /** Pour la liste des réglages ; à lire après [refresh]. */
    fun summary(): String = if (preferences.getInt(Backup.PREFERENCE_DAYS, 0) == 0) "Automatique : désactivée" else period.text.toString()

    fun refresh() {
        val days = preferences.getInt(Backup.PREFERENCE_DAYS, 0)
        period.text = (PERIODS.firstOrNull { it.second == days }?.first ?: "Tous les $days jours") + ", après une synchronisation".takeIf { days > 0 }.orEmpty()
        folder.text = tree()?.let(UiKit::folderName) ?: "À choisir"
        password.text = if (Backup.hasPassword(activity)) "Activé : archives chiffrées" else "Désactivé : archives lisibles par tous"
        last.text = lastResult()
    }

    fun lastResult(): String {
        val time = preferences.getLong(Backup.PREFERENCE_LAST_TIME, 0L)
        return if (time == 0L) "Aucune sauvegarde pour l’instant"
        else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time)) + " : " +
            preferences.getString(Backup.PREFERENCE_LAST_RESULT, "").orEmpty()
    }

    private fun tree(): Uri? = preferences.getString(Backup.PREFERENCE_TREE, null)?.let(Uri::parse)

    private fun choosePeriod() {
        AlertDialog.Builder(activity)
            .setTitle("Sauvegarde automatique")
            .setSingleChoiceItems(PERIODS.map { it.first }.toTypedArray(), PERIODS.indexOfFirst { it.second == preferences.getInt(Backup.PREFERENCE_DAYS, 0) }) { dialog, which ->
                preferences.edit().putInt(Backup.PREFERENCE_DAYS, PERIODS[which].second).apply()
                dialog.dismiss()
                if (PERIODS[which].second > 0 && tree() == null) chooseFolder()
                changed()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun chooseFolder() = activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_FOLDER)

    private fun choosePassword() {
        if (!Backup.hasPassword(activity)) { askNewPassword(); return }
        AlertDialog.Builder(activity)
            .setTitle("Mot de passe des sauvegardes")
            .setMessage("Un changement vaut pour les prochaines archives. Les anciennes gardent leur mot de passe.")
            .setPositiveButton("Changer") { _, _ -> askNewPassword() }
            .setNeutralButton("Désactiver") { _, _ ->
                Backup.setPassword(activity, null)
                changed()
                say("Les prochaines sauvegardes ne seront plus chiffrées.")
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun askNewPassword() {
        val first = field("Mot de passe (8 caractères au moins)")
        val second = field("Confirmer le mot de passe")
        form("Protéger les sauvegardes",
            "Les archives seront chiffrées et contiendront aussi les clés de tes agendas privés. Elles s’ouvrent avec 7-Zip, pas avec l’explorateur Windows.\n\n" +
                "Note ce mot de passe ailleurs : sans lui, une archive est perdue.", "Activer", first, second) {
            val secret = first.text.toString()
            when {
                secret.length < 8 -> "Il faut au moins 8 caractères."
                secret != second.text.toString() -> "Les deux mots de passe sont différents."
                else -> runCatching { Backup.setPassword(activity, secret) }.fold({
                    changed()
                    say("Mot de passe enregistré : les prochaines sauvegardes seront chiffrées.")
                    null
                }, { "Ce téléphone n’a pas pu protéger le mot de passe : ${it.message}" })
            }
        }
    }

    private fun saveNow() {
        if (tree() == null) { saveAfterFolder = true; chooseFolder(); return }
        Busy.thread("pimsync-backup", "Sauvegarde en cours…") {
            val message = runCatching { Backup.runNow(activity.applicationContext) }.getOrElse { "Sauvegarde impossible : ${it.message ?: it.javaClass.simpleName}" }
            activity.runOnUiThread { say(message); changed() }
        }
    }

    /** Vaut pour la sauvegarde automatique et pour « Sauvegarder maintenant ». */
    private fun chooseContent() {
        Busy.thread("pimsync-backup-sources", "Lecture des comptes…") {
            val result = runCatching { BackupSources.others(activity.applicationContext) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val others = result.getOrElse { say("Lecture des comptes impossible : ${it.message ?: it.javaClass.simpleName}"); return@runOnUiThread }
                fun box(id: String, label: String, detail: String) = Box(id, label, detail, BackupSources.isIncluded(activity, id))
                val sections = listOf(
                    "PIMSync" to listOf(
                        box(BackupSources.CONTACTS, "Contacts PIMSync", "Avec leur historique"),
                        box(BackupSources.CALENDARS, "Agendas PIMSync", "Avec leur historique"),
                        box(BackupSources.SETTINGS, "Réglages de PIMSync", "Fréquence, droits par agenda…")),
                    "Contacts des autres comptes" to others.filter { it.kind == BackupOther.Kind.CONTACTS }.map { box(it.id, it.label, "${it.count} contact(s)") },
                    "Autres agendas" to others.filter { it.kind == BackupOther.Kind.CALENDAR }.map { box(it.id, it.label, "${it.count} événement(s)") }
                )
                choose("Que sauvegarder ?", "Ce choix vaut pour la sauvegarde automatique et pour « Sauvegarder maintenant ». Il ne change pas l’export.", sections, "Enregistrer") { checked ->
                    BackupSources.save(activity, sections.flatMap { it.second }.map { it.id }, checked)
                    say("Contenu de la sauvegarde enregistré.")
                }
            }
        }
    }

    /** [option] : précise la restauration sans rien restaurer à elle seule. */
    private class Box(val id: String, val label: String, val detail: String, val checked: Boolean, val option: Boolean = false)

    /** Fenêtre à cases à cocher, par rubrique. Il faut au moins un élément coché pour valider. */
    private fun choose(title: String, note: String, sections: List<Pair<String, List<Box>>>, action: String, done: (Set<String>) -> Unit) {
        val views = mutableListOf<Pair<Box, CheckBox>>()
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(24), activity.dp(4), activity.dp(20), 0)
            addView(activity.text(note, 14f, UiKit.MUTED))
            sections.filter { it.second.isNotEmpty() }.forEach { (name, boxes) ->
                addView(activity.sectionTitle(name))
                boxes.forEach { box ->
                    val view = CheckBox(activity).apply {
                        text = SpannableString("${box.label}\n${box.detail}").apply {
                            setSpan(RelativeSizeSpan(0.85f), box.label.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(ForegroundColorSpan(UiKit.MUTED), box.label.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        textSize = 16f
                        setTextColor(UiKit.TEXT)
                        buttonTintList = UiKit.checkedTint()
                        minHeight = activity.dp(56)
                        isChecked = box.checked
                    }
                    views += box to view
                    addView(view, UiKit.matchWidth())
                }
            }
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(ScrollView(activity).apply { addView(list) })
            .setPositiveButton(action) { _, _ -> done(views.filter { it.second.isChecked }.map { it.first.id }.toSet()) }
            .setNegativeButton("Annuler", null)
            .show()
        fun update() { dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = views.any { !it.first.option && it.second.isChecked } }
        views.forEach { it.second.setOnCheckedChangeListener { _, _ -> update() } }
        update()
    }

    private fun pickArchive() {
        if (preferences.getString("tree_uri", null) == null) { say("Choisis d’abord le dossier partagé PIMSync, puis restaure la sauvegarde."); return }
        activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }, REQUEST_ARCHIVE)
    }

    /** Vrai si le résultat concernait la sauvegarde. */
    fun onActivityResult(requestCode: Int, ok: Boolean, uri: Uri?): Boolean {
        if (requestCode != REQUEST_FOLDER && requestCode != REQUEST_ARCHIVE) return false
        val save = saveAfterFolder
        saveAfterFolder = false
        if (!ok || uri == null) return true
        if (requestCode == REQUEST_ARCHIVE) { open(uri, null); return true }
        try {
            activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            preferences.edit().putString(Backup.PREFERENCE_TREE, uri.toString()).apply()
            say("Dossier de sauvegarde enregistré.")
            if (save) saveNow()
        } catch (error: Exception) {
            say("Impossible de conserver l’accès au dossier : ${error.message}")
        }
        changed()
        return true
    }

    private fun open(uri: Uri, secret: String?) {
        Busy.thread("pimsync-backup-read", "Lecture de la sauvegarde…") {
            val result = runCatching { Backup.read(activity, uri, secret) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.onSuccess(::confirm).onFailure { error ->
                    if (error is BackupPasswordException) askPassword(uri, error.wrong)
                    else say("Restauration impossible : ${error.message ?: error.javaClass.simpleName}")
                }
            }
        }
    }

    private fun askPassword(uri: Uri, wrong: Boolean) {
        val secret = field("Mot de passe")
        form("Sauvegarde protégée", if (wrong) "Mot de passe incorrect, réessaie." else "Saisis le mot de passe de cette archive.", "Ouvrir", secret) {
            if (secret.text.isEmpty()) "Saisis le mot de passe." else { open(uri, secret.text.toString()); null }
        }
    }

    private fun confirm(content: BackupContent) {
        val saved = BackupArchive.engineOf(content).inspectAll().filter { it.state !is fr.pimsync.engine.ObjectState.Deleted }
        fun count(prefix: String) = saved.count { it.objectId.startsWith(prefix) }
        val contacts = saved.count { PimSyncObjects.isContact(it.objectId) }
        val events = count(PimSyncCalendar.EVENT_PREFIX)
        val calendars = count(CalendarDefs.PREFIX)
        fun others(kind: BackupOther.Kind, unit: String) = content.others.mapIndexedNotNull { i, other ->
            if (other.kind == kind) Box("$OTHER$i", other.label, "${other.count} $unit, à copier dans PIMSync", false) else null
        }
        // Coché d'avance : seulement ce qui revient à sa place. Le reste ajoute des copies ou change ce téléphone.
        val sections = listOf(
            "PIMSync" to listOfNotNull(
                Box(BackupSources.CONTACTS, "Contacts PIMSync", "$contacts contact(s)", true).takeIf { contacts > 0 },
                Box(BackupSources.CALENDARS, "Agendas PIMSync", "$events événement(s)", true).takeIf { events + calendars > 0 },
                Box(CHANGED, "Annuler aussi les changements récents", "Revient sur ce qui a été modifié ou supprimé depuis", false, option = true)
                    .takeIf { contacts + events + calendars > 0 },
                Box(BackupSources.SETTINGS, "Réglages de PIMSync", "Remplace ceux de ce téléphone", false).takeIf { content.settings.isNotEmpty() }),
            "Contacts des autres comptes" to others(BackupOther.Kind.CONTACTS, "contact(s)"),
            "Autres agendas" to others(BackupOther.Kind.CALENDAR, "événement(s)")
        )
        if (sections.all { it.second.isEmpty() }) { say("Cette sauvegarde est vide."); return }
        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(content.createdAtMillis))
        val copies = if (content.others.isEmpty()) "" else "\n\nLes autres comptes sont copiés dans PIMSync, donc sur tous tes appareils. " +
            "Rien n’est écrit dans Google, WhatsApp ou la carte SIM. Ce qui est déjà dans PIMSync est ignoré."
        choose("Que restaurer ?", "Sauvegarde du $date, appareil ${content.device}. Ce qui manque est ajouté, rien n’est effacé.$copies", sections, "Restaurer") { checked ->
            restore(content, Backup.Choice(BackupSources.CONTACTS in checked, BackupSources.CALENDARS in checked, CHANGED in checked,
                BackupSources.SETTINGS in checked, content.others.filterIndexed { i, _ -> "$OTHER$i" in checked }))
        }
    }

    private fun restore(content: BackupContent, choice: Backup.Choice) {
        Busy.thread("pimsync-restore", "Restauration en cours, garde PIMSync ouvert…") {
            val message = runCatching { Backup.restore(activity.applicationContext, content, choice) }
                .getOrElse { "Restauration interrompue : ${it.message ?: it.javaClass.simpleName}. Tu peux la relancer sans risque de doublon." }
            activity.runOnUiThread { say(message); changed() }
        }
    }

    private fun field(hint: String) = EditText(activity).apply {
        this.hint = hint
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun form(title: String, message: String?, action: String, vararg fields: EditText, submit: () -> String?) =
        UiKit.form(activity, title, message, action, *fields, submit = submit)

    companion object {
        private const val REQUEST_FOLDER = 50
        private const val REQUEST_ARCHIVE = 54
        private const val CHANGED = "changements"
        private const val OTHER = "autre-"
        private val PERIODS = listOf("Désactivée" to 0, "Chaque jour" to 1, "Chaque semaine" to 7, "Chaque mois" to 30)
    }
}
