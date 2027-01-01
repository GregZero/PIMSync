package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.primaryButton
import fr.pimsync.prototype.UiKit.rounded
import fr.pimsync.prototype.UiKit.text

/**
 * Écran « Déplacer vers PIMSync » : choix du compte source, recherche, cases à cocher,
 * option « retirer de la source », puis copie (et suppression de l'original si demandé).
 */
class ContactMoveActivity : Activity() {
    private val importer by lazy { ContactImportUi(this) }
    private var accounts: List<ContactImportUi.SourceAccount> = emptyList()
    private var current: ContactImportUi.SourceAccount? = null
    private var visible: List<ContactImportUi.SourceContact> = emptyList()
    private val checked = mutableSetOf<Long>()

    private lateinit var chips: LinearLayout
    private lateinit var showApps: CheckBox
    private lateinit var search: EditText
    private lateinit var selectAll: CheckBox
    private lateinit var list: ListView
    private lateinit var removeSource: CheckBox
    private lateinit var go: Button
    private lateinit var empty: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ContactImport.ready(this)) {
            Toast.makeText(this, ContactImport.notReadyMessage, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.GROUND)
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left + dp(16), safe.top + dp(8), safe.right + dp(16), safe.bottom + dp(16))
                insets
            }
        }

        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(context).apply {
                text = "←"
                textSize = 22f
                contentDescription = "Retour"
                background = null
                setTextColor(UiKit.TEXT)
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(text("Déplacer vers PIMSync", 20f, bold = true))
        })
        root.addView(BusyBar(this), UiKit.matchWidth())
        root.addView(text("Depuis quel compte ?", 13f, UiKit.MUTED).apply { setPadding(dp(4), dp(8), 0, dp(8)) })
        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        })
        showApps = CheckBox(this).apply {
            textSize = 14f
            setTextColor(UiKit.MUTED)
            minHeight = dp(48)
            visibility = android.view.View.GONE
            setOnClickListener {
                // Un compte qu'on vient de masquer ne doit pas rester sélectionné.
                if (current in shownAccounts()) renderChips() else select(shownAccounts().firstOrNull())
            }
        }
        root.addView(showApps, UiKit.matchWidth(dp(4)))
        search = EditText(this).apply {
            hint = "Rechercher un contact"
            setSingleLine(true)
            background = rounded(UiKit.CARD, 22, UiKit.BORDER)
            setPadding(dp(16), 0, dp(16), 0)
            minHeight = dp(46)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = renderList()
            })
        }
        root.addView(search, UiKit.matchWidth(dp(8)))

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(UiKit.CARD, 16, UiKit.BORDER)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        selectAll = CheckBox(this).apply {
            setTextColor(UiKit.ACCENT)
            textSize = 15f
            minHeight = dp(48)
            setOnClickListener {
                if (isChecked) checked += visible.map { it.rawContactId } else checked -= visible.map { it.rawContactId }.toSet()
                renderList()
            }
        }
        box.addView(selectAll)
        empty = text("Chargement des comptes…", 14f, UiKit.MUTED).apply { setPadding(dp(8), dp(12), dp(8), dp(12)) }
        box.addView(empty)
        list = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            divider = null
            setOnItemClickListener { _, _, position, _ ->
                val id = visible[position].rawContactId
                if (isItemChecked(position)) checked += id else checked -= id
                refreshCounts()
            }
        }
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })

        removeSource = CheckBox(this).apply {
            isChecked = true
            textSize = 14f
            setTextColor(UiKit.TEXT)
            minHeight = dp(48)
            setOnClickListener { refreshCounts() }
        }
        root.addView(removeSource, UiKit.matchWidth(dp(8)))
        go = primaryButton("Déplacer") { confirm() }
        root.addView(go, UiKit.matchWidth(dp(8)))

        loadAccounts()
    }

    private fun loadAccounts() {
        Busy.thread("pimsync-move-load", "Lecture des contacts…") {
            val result = runCatching { importer.loadAccounts() }
            runOnUiThread {
                result.onSuccess { found ->
                    accounts = found
                    val apps = found.filter { it.isApp }
                    showApps.visibility = if (apps.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                    showApps.text = "Afficher les comptes d’applications (${apps.map { it.shortLabel }.distinct().joinToString(", ")})"
                    select(shownAccounts().firstOrNull())
                }.onFailure { empty.text = "Lecture des contacts impossible : ${it.message ?: it.javaClass.simpleName}" }
            }
        }
    }

    private fun shownAccounts() = accounts.filter { showApps.isChecked || !it.isApp }

    private fun renderChips() {
        chips.removeAllViews()
        shownAccounts().forEach { account ->
            chips.addView(chip("${account.shortLabel} · ${account.contacts.size}", account == current) { select(account) })
        }
        chips.addView(chip("Fichier .vcf", false) { pickVcf() })
    }

    private fun chip(label: String, selected: Boolean, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        stateListAnimator = null
        minHeight = dp(40)
        minimumHeight = dp(40)
        setPadding(dp(14), 0, dp(14), 0)
        setTextColor(if (selected) android.graphics.Color.WHITE else UiKit.TEXT)
        background = if (selected) rounded(UiKit.ACCENT, 20) else rounded(UiKit.CARD, 20, UiKit.BORDER)
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { rightMargin = dp(8) }
    }

    private fun select(account: ContactImportUi.SourceAccount?) {
        current = account
        checked.clear()
        renderChips()
        removeSource.text = "Retirer de « ${account?.label ?: "la source"} » après la copie\n(sinon les fiches apparaissent en double)"
        renderList()
    }

    private fun renderList() {
        val account = current
        val query = search.text.toString().trim().lowercase()
        visible = account?.contacts.orEmpty().filter { query.isEmpty() || it.name.lowercase().contains(query) }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, visible.map { it.name })
        visible.forEachIndexed { index, contact -> list.setItemChecked(index, contact.rawContactId in checked) }
        empty.visibility = if (visible.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        empty.text = when {
            account == null -> "Aucun contact trouvé dans les autres comptes. Tu peux importer un fichier .vcf."
            visible.isEmpty() -> "Aucun contact ne correspond à la recherche."
            else -> ""
        }
        refreshCounts()
    }

    private fun refreshCounts() {
        selectAll.text = "Tout sélectionner (${visible.size})"
        selectAll.isChecked = visible.isNotEmpty() && visible.all { it.rawContactId in checked }
        val n = checked.size
        val verb = if (removeSource.isChecked) "Déplacer" else "Copier"
        go.text = if (n == 0) "$verb vers PIMSync" else "$verb $n contact${if (n > 1) "s" else ""}"
        go.isEnabled = n > 0
        go.alpha = if (n > 0) 1f else 0.5f
    }

    private fun confirm() {
        val account = current ?: return
        val selected = account.contacts.filter { it.rawContactId in checked }
        if (selected.isEmpty()) return
        val move = removeSource.isChecked
        if (!move) {
            execute(selected, move = false)
            return
        }
        // Suppression dans un autre compte : on confirme toujours avant.
        AlertDialog.Builder(this)
            .setTitle("Déplacer ${selected.size} contact(s) ?")
            .setMessage(
                "Ils seront copiés dans PIMSync, puis supprimés de « ${account.label} » " +
                    "(et de ce compte sur ses autres appareils, s'il se synchronise)."
            )
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Déplacer") { _, _ -> execute(selected, move = true) }
            .show()
    }

    private fun execute(selected: List<ContactImportUi.SourceContact>, move: Boolean) {
        go.isEnabled = false
        go.text = "En cours…"
        Busy.thread("pimsync-move", "Copie des contacts…") {
            val message = runCatching { importer.importContacts(selected, move) }
                .getOrElse { "Import impossible : ${it.message ?: it.javaClass.simpleName}" }
            runOnUiThread {
                AlertDialog.Builder(this).setTitle("Terminé").setMessage(message)
                    .setPositiveButton("Fermer") { _, _ -> finish() }
                    .setOnCancelListener { finish() }
                    .show()
            }
        }
    }

    private fun pickVcf() = startActivityForResult(ContactImport.vcfPickerIntent(), REQUEST_VCF)

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQUEST_VCF && resultCode == RESULT_OK && uri != null) ContactImport.forwardVcf(this, uri)
    }

    companion object {
        private const val REQUEST_VCF = 51
    }
}
