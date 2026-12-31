package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import fr.pimsync.engine.ConflictHeads
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.prototype.SharedActivity.Companion.screen
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.primaryButton
import fr.pimsync.prototype.UiKit.rounded
import fr.pimsync.prototype.UiKit.text

/** Écran « Contacts partagés » : les contacts PIMSync, avec une case par contact à partager dans Commun. */
class SharedContactsActivity : Activity() {
    private class Item(val id: String, val name: String)

    private var items: List<Item> = emptyList()
    private var visible: List<Item> = emptyList()
    private var before: Set<String> = emptySet()
    private val checked = mutableSetOf<String>()
    private lateinit var search: EditText
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var save: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = screen("Contacts partagés", scroll = false)
        content.addView(text("Coche les contacts que tes proches doivent voir. Seuls les contacts PIMSync sont proposés : déplace d’abord les autres vers PIMSync.", 13f, UiKit.MUTED)
            .apply { setPadding(dp(4), 0, dp(4), dp(10)) })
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
        content.addView(search, UiKit.matchWidth())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(UiKit.CARD, 16, UiKit.BORDER)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        empty = text("Lecture des contacts…", 14f, UiKit.MUTED).apply { setPadding(dp(8), dp(12), dp(8), dp(12)) }
        box.addView(empty)
        list = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            divider = null
            setOnItemClickListener { _, _, position, _ ->
                val id = visible[position].id
                if (isItemChecked(position)) checked += id else checked -= id
                refreshButton()
            }
        }
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
        save = primaryButton("Enregistrer") { confirm() }
        content.addView(save, UiKit.matchWidth(dp(12)))
        refreshButton()
        load(savedInstanceState?.getStringArrayList(STATE_CHECKED))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (items.isNotEmpty()) outState.putStringArrayList(STATE_CHECKED, ArrayList(checked))
    }

    private fun load(restored: List<String>?) = Busy.thread("pimsync-commun-contacts", "Lecture des contacts…") {
        val result = runCatching {
            val all = SharedActivity.openPersonal(this).inspectAll()
            val found = all.filter { PimSyncObjects.isContact(it.objectId) }.mapNotNull { inspection ->
                val shown = when (val state = inspection.state) {
                    is ObjectState.Current -> state.operation
                    is ObjectState.Conflict -> ConflictHeads.preferredForDisplay(state.concurrentOperations, "")
                    else -> null
                } ?: return@mapNotNull null
                val card = ContactPayload.read(shown, inspection.history)
                Item(inspection.objectId, card.displayName.ifBlank { card.organization }.ifBlank { card.phones.firstOrNull() ?: "Sans nom" })
            }.sortedBy { it.name.lowercase() }
            found to shared(all.associateBy { it.objectId })
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            result.onSuccess { (found, ticked) ->
                items = found
                before = ticked
                checked += restored ?: ticked
                renderList()
            }.onFailure { empty.text = "Lecture impossible : ${it.message ?: it.javaClass.simpleName}" }
        }
    }

    private fun renderList() {
        val query = search.text.toString().trim().lowercase()
        // Les contacts déjà partagés en premier : c'est la liste qu'on vient vérifier.
        visible = items.filter { query.isEmpty() || it.name.lowercase().contains(query) }.sortedBy { it.id !in before }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, visible.map { it.name })
        visible.forEachIndexed { index, item -> list.setItemChecked(index, item.id in checked) }
        empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (items.isEmpty()) "Aucun contact PIMSync pour l’instant." else "Aucun contact ne correspond à la recherche."
        refreshButton()
    }

    private fun refreshButton() {
        val added = (checked - before).size
        val removed = (before - checked).size
        save.isEnabled = added + removed > 0
        save.alpha = if (save.isEnabled) 1f else 0.5f
        save.text = if (added + removed == 0) "Enregistrer" else "Enregistrer (" +
            listOfNotNull("$added à partager".takeIf { added > 0 }, "$removed à retirer".takeIf { removed > 0 }).joinToString(", ") + ")"
    }

    private fun confirm() {
        if ((before - checked).isEmpty()) { write(); return }
        AlertDialog.Builder(this).setTitle("Retirer du partage ?")
            .setMessage("Ces contacts disparaîtront chez tes proches à leur prochaine synchro. Ce qui a déjà été envoyé reste dans l’historique du dossier, et chacun a pu en garder une copie.")
            .setPositiveButton("Enregistrer") { _, _ -> write() }.setNegativeButton("Annuler", null).show()
    }

    private fun write() {
        save.isEnabled = false
        val added = checked - before
        val removed = before - checked
        Busy.thread("pimsync-commun-contacts", "Enregistrement…") {
            val result = runCatching {
                JournalLock.write {
                    val engine = SharedActivity.openPersonal(this)
                    added.forEach { engine.upsert(ShareMark.id(it), ShareMark(true).encode()) }
                    removed.forEach { engine.upsert(ShareMark.id(it), ShareMark(false).encode()) }
                }
                CommonFolder.requestSync(this)
            }
            runOnUiThread {
                Toast.makeText(this, result.fold({ "Partage enregistré. Synchronisation demandée." }, { "Impossible : ${it.message}" }), Toast.LENGTH_LONG).show()
                if (result.isSuccess) finish() else refreshButton()
            }
        }
    }

    companion object {
        private const val STATE_CHECKED = "checked"

        /** Contacts cochés et toujours présents. */
        fun shared(all: Map<String, ObjectInspection>): Set<String> = all.values.filter { it.objectId.startsWith(SharedIds.SHARE) && ShareMark.of(it).shared }
            .map { it.objectId.removePrefix(SharedIds.SHARE) }
            .filter { id -> PimSyncObjects.isContact(id) && all[id]?.state.let { it is ObjectState.Current || it is ObjectState.Conflict } }.toSet()
    }
}
