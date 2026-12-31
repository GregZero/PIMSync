package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentResolver
import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.Ancestry
import fr.pimsync.engine.ComparableVersion
import fr.pimsync.engine.ConflictComparison
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationKind
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.SnapshotStore
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.text
import java.text.DateFormat
import java.util.Date

/** Lists contact and calendar conflicts found in the PIMSync journal and lets the user choose which version to keep. */
class ContactConflictsUi(private val activity: Activity) {
    private data class Conflict(val objectId: String, val versions: List<Operation>, val history: List<Operation>)

    private val preferences = activity.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)

    fun show() {
        withEngine("Recherche des conflits…", { engine -> loadConflicts(engine) }) { conflicts ->
            if (conflicts.isEmpty()) {
                ConflictNotifier.update(activity, preferences, emptySet())
                AlertDialog.Builder(activity)
                    .setTitle("Conflits")
                    .setMessage("Aucun conflit à résoudre dans le journal PIMSync.")
                    .setPositiveButton("Fermer", null)
                    .show()
            } else {
                showList(conflicts)
            }
        }
    }

    private fun loadConflicts(engine: PimSyncEngine): List<Conflict> =
        engine.inspectAll()
            .filter { PimSyncObjects.isSynced(it.objectId) }
            .mapNotNull { inspection ->
                (inspection.state as? ObjectState.Conflict)?.let { Conflict(inspection.objectId, it.concurrentOperations, inspection.history) }
            }

    private fun showList(conflicts: List<Conflict>) {
        AlertDialog.Builder(activity)
            .setTitle("Conflits (${conflicts.size})")
            .setItems(conflicts.map(::title).toTypedArray()) { _, which -> showComparison(conflicts[which]) }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun showComparison(conflict: Conflict) {
        val text = TextView(activity).apply {
            this.text = describe(conflict)
            textSize = 15f
            setPadding(48, 24, 48, 24)
            setTextIsSelectable(true)
        }
        val builder = AlertDialog.Builder(activity)
        if (cards(conflict).size > 1) builder.setNeutralButton("Combiner…") { _, _ -> showMerge(conflict) }
        builder
            .setTitle(title(conflict))
            .setView(ScrollView(activity).apply { addView(text) })
            .setPositiveButton("Choisir…") { _, _ -> showChoice(conflict) }
            .setNegativeButton("Plus tard", null)
            .show()
    }

    private fun showChoice(conflict: Conflict) {
        val options = conflict.versions.map {
            if (it.kind == OperationKind.DELETE) "Supprimer (${label(it)})"
            else "Garder la version de ${label(it)}" + differences(conflict, it).joinToString("") { line -> "\n   $line" }
        }
        AlertDialog.Builder(activity)
            .setTitle("Quelle version conserver ?")
            .setItems(options.toTypedArray()) { _, which -> confirm(conflict, conflict.versions[which]) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun confirm(conflict: Conflict, chosen: Operation) {
        val deleting = chosen.kind == OperationKind.DELETE
        val message = if (deleting) {
            "L’élément sera supprimé sur tous les téléphones après synchronisation. " +
                "Les anciennes versions restent dans le journal PIMSync."
        } else {
            val details = differences(conflict, chosen)
            "La version de ${label(chosen)} deviendra la version commune. L’autre version sera remplacée sur les " +
                "téléphones après synchronisation, mais elle reste dans le journal PIMSync." +
                if (details.isEmpty()) "" else "\n\nValeurs retenues :\n" + details.joinToString("\n") { "• $it" }
        }
        AlertDialog.Builder(activity)
            .setTitle(if (deleting) "Supprimer cet élément ?" else "Confirmer ce choix ?")
            .setMessage(message)
            .setPositiveButton(if (deleting) "Supprimer" else "Confirmer") { _, _ ->
                resolve(conflict, when {
                    deleting -> null
                    // Réécrite au format actuel, avec les corrections faites à la lecture.
                    PimSyncObjects.isContact(chosen.objectId) -> VCardCodec.encode(ContactPayload.read(chosen, conflict.history))
                    else -> chosen.payload.orEmpty()
                })
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    /** Versions encore présentes d'un contact ; vide pour un événement d'agenda, qui se choisit en entier. */
    private fun cards(conflict: Conflict): List<Pair<Operation, PimContactCard>> =
        if (!PimSyncObjects.isContact(conflict.objectId)) emptyList()
        else conflict.versions.filter { it.kind == OperationKind.UPSERT }.map { it to ContactPayload.read(it, conflict.history) }

    /** Choix champ par champ : seuls les champs différents sont demandés, avec une proposition déjà cochée. */
    private fun showMerge(conflict: Conflict) {
        val versions = cards(conflict)
        val contents = versions.map { it.second }
        val base = Ancestry.common(conflict.versions, conflict.history)?.takeIf { it.kind == OperationKind.UPSERT }
            ?.let { ContactPayload.read(it, conflict.history) }
        val fields = ContactMerge.differing(contents)
        val choices = fields.associateWithTo(mutableMapOf()) { ContactMerge.suggest(it, contents, base) }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(activity.dp(20), activity.dp(8), activity.dp(20), activity.dp(8)) }
        with(activity) {
            list.addView(text(
                if (fields.isEmpty()) "Les versions ont le même contenu."
                else "Choisis la valeur à garder pour chaque champ différent. La proposition cochée reprend ce qu’un seul téléphone a modifié ; sinon, elle garde tout quand c’est possible.",
                14f, UiKit.MUTED
            ))
            for (field in fields) {
                list.addView(text(field, 15f, bold = true).apply { setPadding(0, dp(16), 0, dp(4)) })
                val group = RadioGroup(this)
                fun option(label: String, choice: Int, photo: String = "") = group.addView(RadioButton(this).apply {
                    id = View.generateViewId()
                    this.text = label
                    textSize = 14f
                    minHeight = dp(48)
                    buttonTintList = UiKit.checkedTint()
                    ContactPhoto.bitmap(photo)?.let { bitmap ->
                        val image = BitmapDrawable(resources, bitmap).apply { setBounds(0, 0, dp(64), dp(64) * bitmap.height / bitmap.width) }
                        setCompoundDrawablesRelative(null, null, image, null)
                        compoundDrawablePadding = dp(16)
                    }
                    setOnClickListener { choices[field] = choice }
                    isChecked = choices[field] == choice
                })
                // Deux téléphones d'accord sur ce champ : une seule ligne.
                versions.withIndex().groupBy { ContactCardFields.of(it.value.second)[field].orEmpty() }.forEach { (value, same) ->
                    val who = same.joinToString(" et ") { it.value.first.deviceId }
                    val shown = when {
                        value.isBlank() -> "(vide)"
                        field == ContactCardFields.PHOTO -> "Cette photo"
                        else -> value
                    }
                    val index = same.firstOrNull { it.index == choices[field] }?.index ?: same.first().index
                    option("$shown\n$who", index, if (field == ContactCardFields.PHOTO) same.first().value.second.photo else "")
                }
                if (ContactMerge.canKeepAll(field)) option("Tout garder", ContactMerge.ALL)
                list.addView(group)
            }
        }
        AlertDialog.Builder(activity)
            .setTitle("Combiner : ${title(conflict)}")
            .setView(ScrollView(activity).apply { addView(list) })
            .setPositiveButton("Enregistrer") { _, _ -> resolve(conflict, VCardCodec.encode(ContactMerge.build(contents, choices))) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    /** [payload] : contenu retenu, ou null pour supprimer l'élément. */
    private fun resolve(conflict: Conflict, payload: String?) {
        withEngine("Enregistrement de ton choix…", { engine ->
            // The journal may have changed since the list was shown; never resolve a conflict the user has not seen.
            val state = engine.inspect(conflict.objectId).state
            val currentIds = (state as? ObjectState.Conflict)?.concurrentOperations?.map { it.operationId }?.toSet()
            check(currentIds == conflict.versions.map { it.operationId }.toSet()) {
                "Le conflit a changé depuis l’affichage. Rouvre la liste des conflits."
            }
            // upsert/delete join the whole history, so the new operation supersedes every competing version.
            if (payload == null) engine.delete(conflict.objectId) else engine.upsert(conflict.objectId, payload)
            Unit
        }, writes = true) {
            if (preferences.getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)) {
                PimSyncSchedule.requestNow()
            }
            if (preferences.getBoolean(PimSyncCalendar.PREFERENCE_ENABLED, false)) PimSyncCalendar.requestSync()
            toast("Conflit résolu. Synchronisation demandée ; Syncthing transmettra le choix à l’autre téléphone.")
        }
    }

    private fun describe(conflict: Conflict): String = buildString {
        appendLine(
            "${conflict.versions.size} versions de cet élément ont été modifiées en parallèle. " +
                "Elles sont toutes conservées dans le journal : rien n’est écrasé tant que tu n’as pas choisi."
        )
        appendLine()
        conflict.versions.filter { it.kind == OperationKind.DELETE }.forEach {
            appendLine("• ${label(it)} l’a SUPPRIMÉ.")
        }
        val rows = ConflictComparison.compare(conflict.versions.map { operation ->
            ComparableVersion(label(operation), fieldsOf(operation, conflict.history))
        })
        val different = rows.count { it.differs }
        if (rows.isNotEmpty()) {
            appendLine()
            appendLine(if (different == 0) "Les versions ont le même contenu." else "$different champ(s) différent(s), marqués ≠ :")
            appendLine()
        }
        rows.forEach { row ->
            if (row.differs) {
                appendLine("≠ ${row.field}")
                row.values.forEach { (who, value) -> appendLine("    $who : ${value.ifBlank { "(vide)" }}") }
            } else {
                val value = row.values.first().second
                if (value.isNotBlank()) appendLine("= ${row.field} : $value")
            }
        }
    }

    /** Champs qui diffèrent entre les versions, avec leur valeur dans [operation] (vide : « (vide) »). */
    private fun differences(conflict: Conflict, operation: Operation): List<String> {
        val fields = fieldsOf(operation, conflict.history) ?: return emptyList()
        return ConflictComparison.compare(conflict.versions.map { ComparableVersion(it.operationId, fieldsOf(it, conflict.history)) })
            .filter { it.differs }
            .map { row -> "${row.field} : ${fields[row.field].orEmpty().ifBlank { "(vide)" }}" }
    }

    private fun fieldsOf(operation: Operation, history: List<Operation>): Map<String, String>? {
        if (operation.kind == OperationKind.DELETE) return null
        if (operation.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX)) {
            val payload = operation.payload.orEmpty()
            return runCatching {
                EventPayload.unwrap(payload) { CalendarSettings.key(activity, it) }?.let(ICalendarCodec::fields)
                    ?: mapOf("Contenu" to "chiffré (agenda privé verrouillé sur cet appareil)")
            }.getOrElse { mapOf("Contenu brut" to payload) }
        }
        val card = runCatching { ContactPayload.read(operation, history) }.getOrNull()
        return if (card != null) ContactCardFields.of(card) else mapOf("Contenu brut" to operation.payload.orEmpty())
    }

    private fun title(conflict: Conflict): String =
        conflict.versions.firstNotNullOfOrNull { operation ->
            fieldsOf(operation, conflict.history)?.let { it["Nom"] ?: it["Titre"]?.takeIf(String::isNotBlank)?.let { t -> "Agenda : $t" } }?.takeIf(String::isNotBlank)
        } ?: if (conflict.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX)) "Événement sans titre" else "Contact sans nom"

    private fun label(operation: Operation): String {
        val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(operation.createdAtMillis))
        return "${operation.deviceId} ($date)"
    }

    private fun openEngine(): PimSyncEngine {
        val treeUri = preferences.getString("tree_uri", null)?.let(Uri::parse)
            ?: error("Choisissez d’abord le dossier PIMSync partagé dans l’application.")
        val root = DocumentFile.fromTreeUri(activity, treeUri)?.takeIf { it.canRead() && it.canWrite() }
            ?: error("Le dossier PIMSync partagé n’est pas accessible.")
        val deviceId = DeviceIdentity.current(activity, preferences)
        return PimSyncEngine(SnapshotStore(SafOperationStore(activity, root, deviceId)), deviceId)
    }

    private fun <T> withEngine(label: String, work: (PimSyncEngine) -> T, writes: Boolean = false, done: (T) -> Unit) {
        Busy.thread("pimsync-conflicts", label) {
            val outcome = runCatching { if (writes) JournalLock.write { work(openEngine()) } else work(openEngine()) }
            activity.runOnUiThread {
                outcome
                    .onSuccess(done)
                    .onFailure { toast("Impossible : ${it.message ?: it.javaClass.simpleName}") }
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
}
