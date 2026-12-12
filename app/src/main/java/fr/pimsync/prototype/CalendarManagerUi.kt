package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine
import java.util.UUID

/**
 * « Gérer les agendas » : créer, renommer, recolorer ou supprimer un agenda partagé (écrit au journal),
 * choisir son mode sur cet appareil, saisir le mot de passe d'un agenda privé, activer les anniversaires.
 */
class CalendarManagerUi(private val activity: Activity) {
    private val preferences = activity.getSharedPreferences("pimsync-prototype", android.content.Context.MODE_PRIVATE)

    fun show() {
        if (!PimSyncCalendar.ready(activity)) { toast(PimSyncCalendar.notReadyMessage); return }
        work({ loadDefs(it) }) { defs -> showList(defs) }
    }

    private fun loadDefs(engine: PimSyncEngine): List<CalendarDef> {
        val defs = linkedMapOf(CalendarDefs.DEFAULT_ID to CalendarDefs.default())
        engine.inspectAll().filter { it.objectId.startsWith(CalendarDefs.PREFIX) }.forEach { inspection ->
            when (val state = inspection.state) {
                is ObjectState.Current -> runCatching { CalendarDefs.decode(inspection.objectId, state.operation.payload.orEmpty()) }
                    .getOrNull()?.let { defs[it.objectId] = it }
                is ObjectState.Conflict -> state.concurrentOperations.firstNotNullOfOrNull { op ->
                    op.payload?.let { runCatching { CalendarDefs.decode(inspection.objectId, it) }.getOrNull() }
                }?.let { defs[it.objectId] = it }
                is ObjectState.Deleted -> defs.remove(inspection.objectId)
                ObjectState.Missing -> Unit
            }
        }
        return defs.values.toList()
    }

    private fun describe(def: CalendarDef): String {
        val mode = CalendarSettings.mode(activity, def.objectId)
        val lock = when {
            !def.isPrivate -> ""
            CalendarSettings.key(activity, def.objectId) == null -> " — 🔒 privé, verrouillé ici"
            else -> " — 🔒 privé"
        }
        return "${def.name} (${mode.label})$lock"
    }

    private fun showList(defs: List<CalendarDef>) {
        val items = defs.map(::describe) + "＋ Nouvel agenda" +
            ("Anniversaires des contacts : " + if (CalendarSettings.birthdays(activity)) "affichés" else "non affichés")
        AlertDialog.Builder(activity)
            .setTitle("Agendas")
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which < defs.size -> showActions(defs[which])
                    which == defs.size -> create()
                    else -> toggleBirthdays()
                }
            }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun showActions(def: CalendarDef) {
        val locked = def.isPrivate && CalendarSettings.key(activity, def.objectId) == null
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (locked) actions += "Saisir le mot de passe" to { unlock(def) }
        actions += "Sur cet appareil : ${CalendarSettings.mode(activity, def.objectId).label}" to { chooseMode(def) }
        actions += "Renommer" to { rename(def) }
        actions += "Changer la couleur" to { chooseColor(def) }
        if (def.isPrivate && !locked) actions += "Oublier le mot de passe sur cet appareil" to {
            CalendarSettings.setKey(activity, def.objectId, null); syncAndToast("Agenda verrouillé sur cet appareil.")
        }
        if (def.objectId != CalendarDefs.DEFAULT_ID) actions += "Supprimer l’agenda partout" to { confirmDelete(def) }
        AlertDialog.Builder(activity)
            .setTitle(def.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton("Retour", null)
            .show()
    }

    private fun chooseMode(def: CalendarDef) {
        val modes = CalendarMode.values()
        AlertDialog.Builder(activity)
            .setTitle("${def.name} sur cet appareil")
            .setSingleChoiceItems(modes.map { it.label.replaceFirstChar(Char::uppercase) }.toTypedArray(),
                modes.indexOf(CalendarSettings.mode(activity, def.objectId))) { dialog, which ->
                CalendarSettings.setMode(activity, def.objectId, modes[which])
                dialog.dismiss()
                syncAndToast("Réglage enregistré pour cet appareil seulement.")
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun create() {
        val name = field("Nom de l’agenda (ex. Club ciné)")
        val password = field("Mot de passe (vide : agenda non privé)", password = true)
        val confirm = field("Confirmer le mot de passe", password = true)
        AlertDialog.Builder(activity)
            .setTitle("Nouvel agenda")
            .setMessage("Il sera créé sur tous les appareils. Avec un mot de passe, son contenu est chiffré et seuls les appareils où tu le saisis peuvent le lire (son nom reste visible). Un mot de passe oublié ne se récupère pas.")
            .setView(column(name, password, confirm))
            .setPositiveButton("Créer") { _, _ ->
                val title = name.text.toString().trim()
                val secret = password.text.toString()
                when {
                    title.isEmpty() -> toast("Donne un nom à l’agenda.")
                    secret != confirm.text.toString() -> toast("Les deux mots de passe sont différents.")
                    else -> work({ engine ->
                        val id = CalendarDefs.PREFIX + UUID.randomUUID()
                        var def = CalendarDef(id, title, CalendarDefs.COLORS[(title.hashCode() and 0x7fffffff) % CalendarDefs.COLORS.size].second)
                        if (secret.isNotEmpty()) {
                            val salt = CalendarCrypto.newSalt()
                            val key = CalendarCrypto.deriveKey(secret, salt)
                            def = def.copy(salt = salt, check = CalendarCrypto.checkValue(key))
                            CalendarSettings.setKey(activity, id, key)
                        }
                        engine.upsert(id, CalendarDefs.encode(def))
                    }) { syncAndToast("Agenda « $title » créé.") }
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun unlock(def: CalendarDef) {
        val password = field("Mot de passe", password = true)
        AlertDialog.Builder(activity)
            .setTitle("Déverrouiller « ${def.name} »")
            .setView(column(password))
            .setPositiveButton("Valider") { _, _ ->
                val secret = password.text.toString()
                work({ CalendarCrypto.deriveKey(secret, def.salt).takeIf { CalendarCrypto.matches(it, def.check) } }) { key ->
                    if (key == null) toast("Mot de passe incorrect.")
                    else { CalendarSettings.setKey(activity, def.objectId, key); syncAndToast("Agenda déverrouillé sur cet appareil.") }
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun rename(def: CalendarDef) {
        val name = field("Nouveau nom").apply { setText(def.name) }
        AlertDialog.Builder(activity)
            .setTitle("Renommer")
            .setView(column(name))
            .setPositiveButton("Enregistrer") { _, _ ->
                val title = name.text.toString().trim()
                if (title.isNotEmpty()) save(def.copy(name = title), "Agenda renommé partout.")
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun chooseColor(def: CalendarDef) {
        AlertDialog.Builder(activity)
            .setTitle("Couleur de « ${def.name} »")
            .setItems(CalendarDefs.COLORS.map { it.first }.toTypedArray()) { _, which ->
                save(def.copy(color = CalendarDefs.COLORS[which].second), "Couleur changée partout.")
            }
            .show()
    }

    private fun confirmDelete(def: CalendarDef) {
        AlertDialog.Builder(activity)
            .setTitle("Supprimer « ${def.name} » ?")
            .setMessage("L’agenda et tous ses événements disparaîtront de tous les appareils après synchronisation. L’historique reste dans le journal PIMSync.")
            .setPositiveButton("Supprimer") { _, _ ->
                work({ engine ->
                    // On supprime d'abord ses événements, puis l'agenda lui-même.
                    engine.inspectAll().filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }.forEach { inspection ->
                        val payloads = when (val state = inspection.state) {
                            is ObjectState.Current -> listOfNotNull(state.operation.payload)
                            is ObjectState.Conflict -> state.concurrentOperations.mapNotNull { it.payload }
                            else -> emptyList()
                        }
                        if (payloads.any { EventPayload.calendarOf(it) == def.objectId }) engine.delete(inspection.objectId)
                    }
                    engine.delete(def.objectId)
                }) { syncAndToast("Agenda « ${def.name} » supprimé.") }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun toggleBirthdays() {
        val on = !CalendarSettings.birthdays(activity)
        if (on && activity.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toast("Autorise d’abord l’accès aux contacts (activation du compte PIMSync dans Réglages).")
            return
        }
        preferences.edit().putBoolean(PimSyncCalendar.PREFERENCE_BIRTHDAYS, on).apply()
        syncAndToast(if (on) "L’agenda « Anniversaires » va apparaître (contacts avec une date de naissance)." else "Agenda « Anniversaires » retiré de cet appareil.")
    }

    private fun save(def: CalendarDef, message: String) {
        work({ engine -> engine.upsert(def.objectId, CalendarDefs.encode(def)) }) { syncAndToast(message) }
    }

    private fun syncAndToast(message: String) {
        PimSyncCalendar.requestSync()
        toast("$message Synchronisation demandée.")
    }

    private fun field(hint: String, password: Boolean = false) = EditText(activity).apply {
        this.hint = hint
        setSingleLine(true)
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun column(vararg fields: EditText) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 16, 48, 0)
        fields.forEach { addView(it) }
    }

    private fun openEngine(): PimSyncEngine {
        val treeUri = preferences.getString("tree_uri", null)?.let(Uri::parse)
            ?: error("Choisissez d’abord le dossier PIMSync partagé dans l’application.")
        val root = DocumentFile.fromTreeUri(activity, treeUri)?.takeIf { it.canRead() && it.canWrite() }
            ?: error("Le dossier PIMSync partagé n’est pas accessible.")
        val deviceId = DeviceIdentity.current(activity, preferences)
        return PimSyncEngine(SafOperationStore(activity.contentResolver, root, deviceId), deviceId)
    }

    private fun <T> work(task: (PimSyncEngine) -> T, done: (T) -> Unit) {
        Thread({
            val outcome = runCatching { task(openEngine()) }
            activity.runOnUiThread { outcome.onSuccess(done).onFailure { toast("Impossible : ${it.message ?: it.javaClass.simpleName}") } }
        }, "pimsync-calendars").start()
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
}
