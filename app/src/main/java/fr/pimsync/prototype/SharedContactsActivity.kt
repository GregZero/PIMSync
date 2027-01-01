package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import fr.pimsync.engine.ConflictHeads
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.prototype.SharedActivity.Companion.passwordForm
import fr.pimsync.prototype.SharedActivity.Companion.screen
import fr.pimsync.prototype.UiKit.actionRow
import fr.pimsync.prototype.UiKit.activeIf
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.primaryButton
import fr.pimsync.prototype.UiKit.rounded
import fr.pimsync.prototype.UiKit.secondaryButton
import fr.pimsync.prototype.UiKit.stepButton
import fr.pimsync.prototype.UiKit.stepIcon
import fr.pimsync.prototype.UiKit.stepRow
import fr.pimsync.prototype.UiKit.text

/** Écran « Contacts partagés » : chaque contact PIMSync et son bouton à quatre positions (choix de Greg, 1er janvier 2027). */
class SharedContactsActivity : Activity() {
    /** Dans l'ordre du bouton. « Complet » : modifiable, avec la note. */
    enum class Access { NONE, READ, EDIT, FULL;
        val editable get() = this == EDIT || this == FULL
    }
    /** [note] sans « Complet » : seulement un partage en lecture fait avant la 0.4.65, qui garde son réglage tant qu'on n'y touche pas. */
    data class Choice(val access: Access, val note: Boolean = access == Access.FULL) {
        fun mark() = if (access == Access.NONE) ShareMark(false) else ShareMark(true, editable = access.editable, notes = note)
    }
    data class Counts(val shared: Int, val editable: Int, val notes: Int)
    private class Item(val id: String, val name: String, val hasNote: Boolean)

    private var items: List<Item> = emptyList()
    private var visible: List<Item> = emptyList()
    private var before: Map<String, Choice> = emptyMap()
    private val chosen = mutableMapOf<String, Choice>()
    private var hasPassword = false
    private lateinit var search: EditText
    private lateinit var empty: TextView
    private lateinit var passwordBox: LinearLayout
    private lateinit var several: FrameLayout
    /** Contacts cochés pour recevoir le même réglage ; null hors sélection. */
    private var selected: MutableSet<String>? = null
    private lateinit var save: Button

    private val steps = UiKit.SHARE_STEPS
    private val adapter = object : BaseAdapter() {
        override fun getCount() = visible.size
        override fun getItem(position: Int) = visible[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, old: View?, parent: ViewGroup?): View = row(visible[position])
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = screen("Contacts partagés", scroll = false)
        passwordBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(passwordBox, UiKit.matchWidth(dp(4)))
        search = EditText(this).apply {
            hint = "Rechercher un contact"
            setSingleLine(true)
            background = rounded(UiKit.CARD, 22, UiKit.BORDER)
            setPadding(dp(16), 0, dp(16), 0)
            minHeight = dp(48)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = renderList()
            })
        }
        content.addView(search, UiKit.matchWidth(dp(8)))
        several = FrameLayout(this)
        content.addView(several, UiKit.matchWidth(dp(8)))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(UiKit.CARD, 16, UiKit.BORDER)
            setPadding(dp(1), dp(4), dp(1), dp(4))
        }
        empty = text("Lecture des contacts…", 14f, UiKit.MUTED).apply { setPadding(dp(8), dp(12), dp(8), dp(12)) }
        box.addView(empty)
        box.addView(ListView(this).apply { divider = android.graphics.drawable.ColorDrawable(UiKit.BORDER); dividerHeight = dp(1); adapter = this@SharedContactsActivity.adapter }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        save = primaryButton("Enregistrer") { confirm() }
        content.addView(save, UiKit.matchWidth(dp(12)))
        refreshButtons()
        load(savedInstanceState?.getStringArrayList(STATE_CHOSEN))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (items.isNotEmpty()) outState.putStringArrayList(STATE_CHOSEN, ArrayList(chosen.map { (id, choice) -> "${choice.access}|${choice.note}|$id" }))
    }

    private fun load(restored: List<String>?) = Busy.thread("pimsync-commun-contacts", "Lecture des contacts…") {
        val result = runCatching {
            val engine = SharedActivity.openPersonal(this)
            val identity = SharedIdentity.read(engine)
            val inspections = engine.inspectAll()
            val found = inspections.filter { PimSyncObjects.isContact(it.objectId) }.mapNotNull { inspection ->
                val shown = when (val state = inspection.state) {
                    is ObjectState.Current -> state.operation
                    is ObjectState.Conflict -> ConflictHeads.preferredForDisplay(state.concurrentOperations, "")
                    else -> null
                } ?: return@mapNotNull null
                val card = ContactPayload.read(shown, inspection.history)
                Item(inspection.objectId, card.displayName.ifBlank { card.organization }.ifBlank { card.phones.firstOrNull() ?: "Sans nom" }, card.notes.any(String::isNotBlank))
            }.sortedBy { it.name.lowercase() }
            Triple(found, choices(inspections.associateBy { it.objectId }, identity), identity?.lock != null)
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            result.onSuccess { (found, current, password) ->
                items = found
                before = current
                hasPassword = password
                chosen += current
                restored?.map { it.split('|', limit = 3) }?.forEach { (access, note, id) -> chosen[id] = Choice(Access.valueOf(access), note.toBoolean()) }
                renderList()
            }.onFailure { empty.text = "Lecture impossible : ${it.message ?: it.javaClass.simpleName}" }
        }
    }

    @Deprecated("Retour : quitte d'abord la sélection")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (selected != null) select(null) else super.onBackPressed() }

    // --- Affichage ---

    private fun choice(id: String) = chosen[id] ?: Choice(Access.NONE)

    private fun renderList() {
        val query = search.text.toString().trim().lowercase()
        // Les contacts déjà partagés en premier : c'est la liste qu'on vient vérifier.
        visible = items.filter { query.isEmpty() || it.name.lowercase().contains(query) }.sortedBy { it.id !in before }
        empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (items.isEmpty()) "Aucun contact PIMSync pour l’instant. Déplace d’abord tes contacts vers PIMSync." else "Aucun contact ne correspond à la recherche."
        refresh()
    }

    private fun refresh() { adapter.notifyDataSetChanged(); refreshButtons() }

    private fun row(item: Item): View {
        val current = choice(item.id)
        val state = steps[current.access.ordinal].label + if (current.note && current.access == Access.READ) ", avec la note" else ""
        val ticked = selected ?: return stepRow(item.name, state, stepButton(steps, current.access.ordinal, item.name) { set(listOf(item.id), Access.entries[it]) })
        val box = tick("${item.name}, $state", item.id in ticked) { on -> if (on) ticked += item.id else ticked -= item.id; refreshSeveral() }
        return stepRow(item.name, state, stepIcon(steps[current.access.ordinal], steps[current.access.ordinal].color).apply { setPadding(dp(9), dp(8), dp(9), dp(8)) }).apply {
            addView(box, 0)
            setPadding(dp(4), dp(8), dp(10), dp(8))
            setOnClickListener { box.toggle() }
        }
    }

    private fun tick(label: String, on: Boolean, change: (Boolean) -> Unit) = CheckBox(this).apply {
        contentDescription = label
        buttonTintList = UiKit.checkedTint()
        minWidth = dp(44)
        minHeight = dp(44)
        isChecked = on
        setOnCheckedChangeListener { _, checked -> change(checked) }
    }

    private fun set(targets: Collection<String>, access: Access) {
        targets.filter { choice(it).access != access }.forEach { chosen[it] = Choice(access) }
        refresh()
    }

    private fun select(ids: Set<String>?) { selected = ids?.toMutableSet(); refresh() }

    /** Un bouton, puis, quand on a touché « Sélectionner », les quatre positions pour tous les contacts cochés. */
    private fun refreshSeveral() {
        several.removeAllViews()
        val ticked = selected
        if (ticked == null) {
            several.addView(secondaryButton("Sélectionner plusieurs contacts") { select(emptySet()) }.activeIf(visible.isNotEmpty()))
            return
        }
        val shown = visible.map { it.id }
        val same = ticked.map { choice(it).access.ordinal }.distinct().singleOrNull() ?: -1
        several.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(UiKit.CARD, 14, UiKit.BORDER)
            minimumHeight = dp(56)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(tick("Tout cocher", shown.isNotEmpty() && ticked.containsAll(shown)) { on -> if (on) ticked += shown else ticked -= shown.toSet(); refresh() })
            addView(text(if (ticked.isEmpty()) "Tout" else "${ticked.size} coché(s)", 14f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stepButton(steps, same, "Contacts cochés") { selected = null; set(ticked, Access.entries[it]) }.activeIf(ticked.isNotEmpty()))
            addView(text("✕", 20f, UiKit.MUTED).apply {
                gravity = Gravity.CENTER
                contentDescription = "Quitter la sélection"
                isFocusable = true
                setOnClickListener { select(null) }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
        })
    }

    private fun refreshPassword() {
        passwordBox.removeAllViews()
        val editable = chosen.values.any { it.access.editable }
        passwordBox.addView(actionRow("Mot de passe pour modifier", when {
            hasPassword -> "Choisi. Touche pour le changer ou le retirer"
            editable -> "À choisir, sinon personne d’autre que toi ne peut modifier"
            else -> "Demandé au premier contact modifiable"
        }) { changePassword() }.activeIf(hasPassword || editable), UiKit.matchWidth())
    }

    private fun changes(): Map<String, Choice> = chosen.filter { (id, choice) -> choice != (before[id] ?: Choice(Access.NONE)) }

    private fun refreshButtons() {
        refreshSeveral()
        refreshPassword()
        val changed = changes().size
        save.isEnabled = changed > 0
        save.alpha = if (changed > 0) 1f else 0.5f
        save.text = if (changed == 0) "Enregistrer" else "Enregistrer ($changed changement(s))"
    }

    // --- Enregistrement ---

    private fun confirm() {
        val changes = changes()
        val removed = changes.count { it.value.access == Access.NONE }
        fun next() {
            if (!hasPassword && changes.any { it.value.access.editable }) passwordForm { write(changes, it) } else write(changes, null)
        }
        if (removed == 0) { next(); return }
        AlertDialog.Builder(this).setTitle("Retirer $removed contact(s) du partage ?")
            .setMessage("Ils disparaîtront chez tes proches à leur prochaine synchro. Ce qui a déjà été envoyé reste dans l’historique du dossier, et chacun a pu en garder une copie.")
            .setPositiveButton("Enregistrer") { _, _ -> next() }.setNegativeButton("Annuler", null).show()
    }

    private fun changePassword() {
        if (!hasPassword) { passwordForm { savePassword(it) }; return }
        AlertDialog.Builder(this).setTitle("Mot de passe pour modifier")
            .setMessage("Il vaut pour tous tes contacts « Modifiable » et « Complet ». PIMSync ne peut pas te le réafficher.\n\nSi tu le changes ou le retires, l’ancien ne sert plus.")
            .setPositiveButton("Changer") { _, _ -> passwordForm { savePassword(it) } }
            .setNeutralButton("Retirer") { _, _ -> savePassword(null) }
            .setNegativeButton("Annuler", null).show()
    }

    /** Enregistré aussitôt, sans attendre les réglages en cours dans la liste. */
    private fun savePassword(password: String?) = Busy.thread("pimsync-commun-contacts", "Enregistrement du mot de passe…") {
        val result = runCatching {
            val lock = password?.let(SharedKeys::lock)
            JournalLock.write {
                val engine = SharedActivity.openPersonal(this)
                settle(engine)
                SharedIdentity.read(engine)?.let { engine.upsert(SharedIds.IDENTITY, it.copy(lock = lock).encode()) }
            }
            CommonFolder.requestSync(this)
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (result.isSuccess) hasPassword = password != null
            Toast.makeText(this, result.fold({ if (password != null) "Mot de passe enregistré." else "Mot de passe retiré : personne d’autre que toi ne peut modifier." }, { "Impossible : ${it.message}" }), Toast.LENGTH_LONG).show()
            refreshPassword()
        }
    }

    /** [password] : mot de passe de modification choisi avec le premier contact modifiable. */
    private fun write(changes: Map<String, Choice>, password: String?) {
        save.isEnabled = false
        Busy.thread("pimsync-commun-contacts", "Enregistrement…") {
            val result = runCatching {
                val lock = password?.let(SharedKeys::lock)
                JournalLock.write {
                    val engine = SharedActivity.openPersonal(this)
                    settle(engine)
                    changes.forEach { (id, choice) -> engine.upsert(ShareMark.id(id), choice.mark().encode()) }
                    if (lock != null) SharedIdentity.read(engine)?.let { engine.upsert(SharedIds.IDENTITY, it.copy(lock = lock).encode()) }
                }
                CommonFolder.requestSync(this)
            }
            runOnUiThread {
                Toast.makeText(this, result.fold({ "Partage enregistré. Synchronisation demandée." }, { "Impossible : ${it.message}" }), Toast.LENGTH_LONG).show()
                if (result.isSuccess) finish() else refreshButtons()
            }
        }
    }

    companion object {
        private const val STATE_CHOSEN = "chosen"

        /** Réglage des contacts partagés et toujours présents. Cochés avant la 0.4.65, ils suivent encore les réglages communs de [identity]. */
        fun choices(all: Map<String, ObjectInspection>, identity: SharedIdentity?): Map<String, Choice> = marks(all).mapValues { (_, mark) ->
            val note = mark.notes ?: (identity?.notes == true)
            Choice(if (!(mark.editable ?: (identity?.lock != null))) Access.READ else if (note) Access.FULL else Access.EDIT, note)
        }

        fun counts(all: Map<String, ObjectInspection>, identity: SharedIdentity?) =
            choices(all, identity).values.let { list -> Counts(list.size, list.count { it.access.editable }, list.count { it.note }) }

        /** Donne à chaque contact partagé son propre réglage, sans rien changer à ce qu'il vaut : à faire avant de toucher aux réglages communs. */
        fun settle(engine: PimSyncEngine) {
            val all = engine.inspectAll().associateBy { it.objectId }
            val choices = choices(all, SharedIdentity.read(engine))
            marks(all).filterValues { it.editable == null || it.notes == null }.keys.forEach { engine.upsert(ShareMark.id(it), choices.getValue(it).mark().encode()) }
        }

        private fun marks(all: Map<String, ObjectInspection>): Map<String, ShareMark> = all.values.filter { it.objectId.startsWith(SharedIds.SHARE) }
            .associate { it.objectId.removePrefix(SharedIds.SHARE) to ShareMark.of(it) }
            .filter { (id, mark) -> mark.shared && PimSyncObjects.isContact(id) && all[id]?.state.let { it is ObjectState.Current || it is ObjectState.Conflict } }
    }
}
