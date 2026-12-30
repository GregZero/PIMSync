package fr.pimsync.prototype

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.prototype.UiKit.card
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.primaryButton
import fr.pimsync.prototype.UiKit.rounded
import fr.pimsync.prototype.UiKit.secondaryButton
import fr.pimsync.prototype.UiKit.sectionTitle
import fr.pimsync.prototype.UiKit.switchRow
import fr.pimsync.prototype.UiKit.text
import java.util.UUID

/**
 * Écran « Agendas » : la liste des agendas partagés, puis une page par agenda (nom et couleur partout,
 * droits sur ce téléphone, mot de passe, suppression) et l'interrupteur des anniversaires.
 */
class CalendarManagerActivity : Activity() {
    /** [clearEvents] : événements d'un agenda privé encore écrits en clair dans leur version actuelle. */
    private data class Item(val def: CalendarDef, val clearEvents: Int)

    private val preferences by lazy { getSharedPreferences("pimsync-prototype", MODE_PRIVATE) }
    private var items: List<Item> = emptyList()
    private var openId: String? = null
    private var working = false

    private lateinit var title: TextView
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!PimSyncCalendar.ready(this)) { toast(PimSyncCalendar.notReadyMessage); finish(); return }
        openId = savedInstanceState?.getString(STATE_OPEN)
        window.statusBarColor = UiKit.GROUND
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.GROUND)
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        title = text("Agendas", 20f, bold = true)
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(16), dp(4))
            addView(Button(context).apply {
                text = "←"
                textSize = 22f
                contentDescription = "Retour"
                background = null
                setTextColor(UiKit.TEXT)
                setOnClickListener { goBack() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        scroll = ScrollView(this).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(text("Lecture du journal…", 14f, UiKit.MUTED).apply { setPadding(dp(4), dp(12), 0, 0) })
        reload()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_OPEN, openId)
    }

    @Deprecated("Retour vers la liste avant de fermer l'écran")
    override fun onBackPressed() = goBack()

    private fun goBack() {
        if (openId == null) finish() else open(null)
    }

    private fun open(id: String?) {
        openId = id
        render()
        scroll.scrollTo(0, 0)
    }

    // --- Affichage ---

    private fun render() {
        content.removeAllViews()
        val item = items.firstOrNull { it.def.objectId == openId }
        if (item == null) { openId = null; renderList() } else renderDetail(item)
    }

    private fun renderList() {
        title.text = "Agendas"
        content.addView(sectionTitle("Agendas partagés"))
        content.addView(card().apply {
            setPadding(0, dp(4), 0, dp(4))
            items.forEachIndexed { index, item ->
                if (index > 0) addView(divider())
                addView(calendarRow(item))
            }
        }, UiKit.matchWidth())
        content.addView(primaryButton("Nouvel agenda") { create() }, UiKit.matchWidth(dp(12)))

        content.addView(sectionTitle("Sur ce téléphone"))
        content.addView(switchRow("Afficher les anniversaires", "Agenda créé à partir des dates de naissance de tes contacts",
            CalendarSettings.birthdays(this)) { on -> setBirthdays(on) }, UiKit.matchWidth())
    }

    private fun calendarRow(item: Item) = LinearLayout(this).apply {
        val def = item.def
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(68)
        setPadding(dp(16), dp(10), dp(14), dp(10))
        isClickable = true
        isFocusable = true
        contentDescription = "${def.name}. ${summary(item)}"
        setOnClickListener { open(def.objectId) }
        addView(View(context).apply { background = rounded(def.color, 10) },
            LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(14) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(def.name, 16f, bold = true))
            addView(text(summary(item), 13f, if (isLocked(def)) UiKit.WARN else UiKit.MUTED))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text("›", 24f, UiKit.MUTED))
    }

    private fun summary(item: Item): String {
        val def = item.def
        val state = when {
            isLocked(def) -> "Verrouillé : mot de passe à saisir"
            else -> when (CalendarSettings.mode(this, def.objectId)) {
                CalendarMode.EDITABLE -> "Affiché, tu peux le modifier"
                CalendarMode.READ_ONLY -> "Affiché en lecture seule"
                CalendarMode.HIDDEN -> "Masqué sur ce téléphone"
            }
        }
        return if (def.isPrivate) "🔒 Privé · $state" else state
    }

    private fun renderDetail(item: Item) {
        val def = item.def
        title.text = def.name
        if (isLocked(def)) {
            content.addView(card().apply {
                addView(text("Agenda verrouillé", 16f, UiKit.WARN_TEXT, bold = true))
                addView(text("Saisis son mot de passe pour l’afficher sur ce téléphone.", 14f, UiKit.MUTED))
                addView(primaryButton("Saisir le mot de passe") { unlock(def) }, UiKit.matchWidth(dp(12)))
            }, UiKit.matchWidth(dp(6)))
        }

        content.addView(sectionTitle("Sur tous les appareils"))
        content.addView(secondaryButton("Renommer") { rename(def) }, UiKit.matchWidth())
        content.addView(card().apply {
            addView(text("Couleur", 15f, bold = true))
            addView(LinearLayout(context).apply {
                CalendarDefs.COLORS.forEach { (name, color) -> addView(swatch(def, name, color), LinearLayout.LayoutParams(0, dp(48), 1f)) }
            }, UiKit.matchWidth(dp(4)))
        }, UiKit.matchWidth(dp(10)))

        content.addView(sectionTitle("Sur ce téléphone seulement"))
        content.addView(card().apply {
            setPadding(dp(10), dp(6), dp(14), dp(6))
            CalendarMode.values().forEach { addView(modeRow(def, it)) }
        }, UiKit.matchWidth())

        content.addView(sectionTitle("Mot de passe"))
        when {
            def.objectId == CalendarDefs.DEFAULT_ID -> content.addView(note(
                "L’agenda « PIMSync » reçoit les imports, il ne peut pas être privé. Pour des événements confidentiels, crée un autre agenda."))
            !def.isPrivate -> {
                content.addView(secondaryButton("Ajouter un mot de passe") { protect(def) }, UiKit.matchWidth())
                content.addView(note("Sans mot de passe, le contenu est lisible dans le dossier partagé."))
            }
            isLocked(def) -> content.addView(note("Le contenu de cet agenda est chiffré."))
            else -> {
                if (item.clearEvents > 0) content.addView(
                    secondaryButton("Terminer le chiffrement (${item.clearEvents} événement(s) en clair)") { finishProtection(def) }, UiKit.matchWidth())
                content.addView(secondaryButton("Oublier le mot de passe sur ce téléphone") { forget(def) },
                    UiKit.matchWidth(if (item.clearEvents > 0) dp(8) else 0))
                content.addView(note("Le contenu est chiffré dans le dossier partagé. L’oublier ici verrouille l’agenda sur ce téléphone, sans rien effacer ailleurs."))
            }
        }

        if (def.objectId != CalendarDefs.DEFAULT_ID) {
            content.addView(sectionTitle("Suppression"))
            content.addView(secondaryButton("Supprimer l’agenda partout") { confirmDelete(def) }.apply { setTextColor(UiKit.DANGER) }, UiKit.matchWidth())
        }
    }

    private fun swatch(def: CalendarDef, name: String, color: Int): View {
        val selected = def.color == color
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            contentDescription = name + if (selected) ", couleur actuelle" else ""
            setOnClickListener { if (!selected) save(def.copy(color = color), "Couleur changée partout.") }
            addView(text(if (selected) "✓" else "", 16f, UiKit.CARD, bold = true).apply {
                gravity = Gravity.CENTER
                background = rounded(color, 16)
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
        }
    }

    private fun modeRow(def: CalendarDef, mode: CalendarMode) = LinearLayout(this).apply {
        val selected = CalendarSettings.mode(context, def.objectId) == mode
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(60)
        isClickable = true
        isFocusable = true
        contentDescription = "${mode.label}. ${mode.explanation}" + if (selected) ". Choisi" else ""
        setOnClickListener {
            if (!selected) {
                CalendarSettings.setMode(this@CalendarManagerActivity, def.objectId, mode)
                render()
                syncAndToast("Réglage enregistré pour ce téléphone.")
            }
        }
        addView(RadioButton(context).apply {
            isChecked = selected
            isClickable = false
            isFocusable = false
            buttonTintList = UiKit.checkedTint()
        })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, 0, 0)
            addView(text(mode.label.replaceFirstChar(Char::uppercase), 16f, bold = selected))
            addView(text(mode.explanation, 13f, UiKit.MUTED))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(UiKit.BORDER)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { leftMargin = dp(50) }
    }

    private fun note(value: String) = text(value, 13f, UiKit.MUTED).apply { setPadding(dp(4), dp(8), dp(4), 0) }

    private fun isLocked(def: CalendarDef) = def.isPrivate && CalendarSettings.key(this, def.objectId) == null

    // --- Actions ---

    private fun setBirthdays(on: Boolean) {
        if (on && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_CONTACTS)
            return
        }
        preferences.edit().putBoolean(PimSyncCalendar.PREFERENCE_BIRTHDAYS, on).apply()
        syncAndToast(if (on) "L’agenda « Anniversaires » va apparaître." else "Agenda « Anniversaires » retiré de ce téléphone.")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CONTACTS) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) setBirthdays(true)
        else toast("Sans accès aux contacts, les anniversaires ne peuvent pas être affichés.")
        render()
    }

    private fun create() {
        val name = field("Nom de l’agenda (ex. Club ciné)")
        val password = field("Mot de passe (facultatif)", password = true)
        val confirm = field("Confirmer le mot de passe", password = true)
        form("Nouvel agenda",
            "Il sera créé sur tous tes appareils. Avec un mot de passe, son contenu est chiffré (son nom reste visible). Un mot de passe oublié ne se récupère pas.",
            "Créer", name, password, confirm) {
            val label = name.text.toString().trim()
            val secret = password.text.toString()
            when {
                label.isEmpty() -> "Donne un nom à l’agenda."
                secret != confirm.text.toString() -> "Les deux mots de passe sont différents."
                else -> {
                    work({ engine ->
                        val id = CalendarDefs.PREFIX + UUID.randomUUID()
                        var def = CalendarDef(id, label, CalendarDefs.COLORS[(label.hashCode() and 0x7fffffff) % CalendarDefs.COLORS.size].second)
                        if (secret.isNotEmpty()) def = withPassword(def, secret)
                        engine.upsert(id, CalendarDefs.encode(def))
                    }) { syncAndToast("Agenda « $label » créé."); reload() }
                    null
                }
            }
        }
    }

    private fun rename(def: CalendarDef) {
        val name = field("Nouveau nom").apply { setText(def.name); setSelection(text.length) }
        form("Renommer", null, "Enregistrer", name) {
            val label = name.text.toString().trim()
            if (label.isEmpty()) "Donne un nom à l’agenda."
            else { save(def.copy(name = label), "Agenda renommé partout."); null }
        }
    }

    private fun unlock(def: CalendarDef) {
        val password = field("Mot de passe", password = true)
        form("Déverrouiller « ${def.name} »", null, "Valider", password) {
            val secret = password.text.toString()
            if (secret.isEmpty()) "Saisis le mot de passe."
            else {
                work({ CalendarCrypto.deriveKey(secret, def.salt).takeIf { CalendarCrypto.matches(it, def.check) } }) { key ->
                    if (key == null) toast("Mot de passe incorrect.")
                    else { CalendarSettings.setKey(this, def.objectId, key); syncAndToast("Agenda déverrouillé sur ce téléphone."); reload() }
                }
                null
            }
        }
    }

    private fun forget(def: CalendarDef) {
        AlertDialog.Builder(this)
            .setTitle("Verrouiller « ${def.name} » ici ?")
            .setMessage("L’agenda disparaîtra de ce téléphone jusqu’à ce que tu saisisses à nouveau son mot de passe.")
            .setPositiveButton("Verrouiller") { _, _ ->
                CalendarSettings.setKey(this, def.objectId, null)
                render()
                syncAndToast("Agenda verrouillé sur ce téléphone.")
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun protect(def: CalendarDef) {
        val password = field("Mot de passe", password = true)
        val confirm = field("Confirmer le mot de passe", password = true)
        form("Protéger « ${def.name} »",
            "Les événements seront chiffrés. Sur tes autres appareils, l’agenda disparaîtra jusqu’à ce que tu y saisisses le mot de passe.\n\n" +
                "À savoir : le journal garde son historique. Ce qui a déjà été écrit en clair reste lisible dans les anciens fichiers du dossier partagé.\n\n" +
                "Un mot de passe oublié ne se récupère pas.",
            "Protéger", password, confirm) {
            val secret = password.text.toString()
            when {
                secret.isEmpty() -> "Saisis un mot de passe."
                secret != confirm.text.toString() -> "Les deux mots de passe sont différents."
                else -> {
                    toast("Chiffrement en cours, garde PIMSync ouvert…")
                    work({ engine ->
                        val targets = eventsToEncrypt(engine, def.objectId)
                        // L'agenda devient privé d'abord : les événements ajoutés ensuite sont chiffrés d'office.
                        val secured = withPassword(def, secret)
                        engine.upsert(def.objectId, CalendarDefs.encode(secured))
                        encrypt(engine, targets, CalendarSettings.key(this, def.objectId)!!)
                    }) { count -> syncAndToast("Agenda protégé, $count événement(s) chiffré(s)."); reload() }
                    null
                }
            }
        }
    }

    private fun finishProtection(def: CalendarDef) {
        val key = CalendarSettings.key(this, def.objectId) ?: return
        work({ engine -> encrypt(engine, eventsToEncrypt(engine, def.objectId), key) }) { count ->
            syncAndToast("$count événement(s) chiffré(s)."); reload()
        }
    }

    /** Pose un sel et un témoin sur l'agenda, et garde la clé sur ce téléphone. */
    private fun withPassword(def: CalendarDef, secret: String): CalendarDef {
        val salt = CalendarCrypto.newSalt()
        val key = CalendarCrypto.deriveKey(secret, salt)
        CalendarSettings.setKey(this, def.objectId, key)
        return def.copy(salt = salt, check = CalendarCrypto.checkValue(key))
    }

    /** Événements en clair de l'agenda. Refuse tant qu'une modification locale ou un conflit pourrait se croiser avec le chiffrement. */
    private fun eventsToEncrypt(engine: PimSyncEngine, defId: String): Map<String, String> {
        check(!ContentResolver.isSyncActive(PimSyncAccount.account(), CalendarContract.AUTHORITY)) {
            "une synchronisation est en cours, réessaie dans un instant."
        }
        val pending = PimSyncCalendar.ourCalendars(this).entries.firstOrNull { it.value == PimSyncCalendar.androidName(defId) }
            ?.let { PimSyncCalendar.hasPendingChanges(this, it.key) } ?: false
        check(!pending) { "des modifications attendent d’être envoyées. Synchronise l’agenda, puis recommence." }
        val events = engine.inspectAll().filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }
        check(events.none { it.state is ObjectState.Conflict && payloads(it).any { p -> EventPayload.calendarOf(p) == defId } }) {
            "cet agenda a des conflits à régler d’abord (onglet Agenda)."
        }
        return clearEvents(events, defId)
    }

    private fun clearEvents(all: List<ObjectInspection>, defId: String): Map<String, String> = all
        .filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) && it.state is ObjectState.Current }
        .mapNotNull { inspection -> payloads(inspection).firstOrNull()?.let { inspection.objectId to it } }
        .filter { (_, payload) -> !EventPayload.isEncrypted(payload) && EventPayload.calendarOf(payload) == defId }
        .toMap()

    private fun encrypt(engine: PimSyncEngine, events: Map<String, String>, key: ByteArray): Int {
        events.forEach { (id, payload) -> engine.upsert(id, EventPayload.encryptClear(payload, key)) }
        return events.size
    }

    private fun payloads(inspection: ObjectInspection): List<String> = when (val state = inspection.state) {
        is ObjectState.Current -> listOfNotNull(state.operation.payload)
        is ObjectState.Conflict -> state.concurrentOperations.mapNotNull { it.payload }
        else -> emptyList()
    }

    private fun confirmDelete(def: CalendarDef) {
        AlertDialog.Builder(this)
            .setTitle("Supprimer « ${def.name} » ?")
            .setMessage("L’agenda et tous ses événements disparaîtront de tous les appareils après synchronisation. L’historique reste dans le journal PIMSync.")
            .setPositiveButton("Supprimer") { _, _ ->
                work({ engine ->
                    // On supprime d'abord ses événements, puis l'agenda lui-même.
                    engine.inspectAll().filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }.forEach { inspection ->
                        if (payloads(inspection).any { EventPayload.calendarOf(it) == def.objectId }) engine.delete(inspection.objectId)
                    }
                    engine.delete(def.objectId)
                }) { syncAndToast("Agenda « ${def.name} » supprimé."); openId = null; reload() }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun save(def: CalendarDef, message: String) {
        work({ engine -> engine.upsert(def.objectId, CalendarDefs.encode(def)) }) { syncAndToast(message); reload() }
    }

    // --- Journal ---

    private fun reload() = work(::load) { items = it; render() }

    private fun load(engine: PimSyncEngine): List<Item> {
        val defs = linkedMapOf(CalendarDefs.DEFAULT_ID to CalendarDefs.default())
        val all = engine.inspectAll()
        all.filter { it.objectId.startsWith(CalendarDefs.PREFIX) }.forEach { inspection ->
            if (inspection.state is ObjectState.Deleted) defs.remove(inspection.objectId)
            else payloads(inspection).firstNotNullOfOrNull { runCatching { CalendarDefs.decode(inspection.objectId, it) }.getOrNull() }
                ?.let { defs[it.objectId] = it }
        }
        return defs.values.map { Item(it, if (it.isPrivate) clearEvents(all, it.objectId).size else 0) }
    }

    private fun openEngine(): PimSyncEngine {
        val treeUri = preferences.getString("tree_uri", null)?.let(Uri::parse)
            ?: error("choisis d’abord le dossier PIMSync partagé dans Réglages.")
        val root = DocumentFile.fromTreeUri(this, treeUri)?.takeIf { it.canRead() && it.canWrite() }
            ?: error("le dossier PIMSync partagé n’est pas accessible.")
        val deviceId = DeviceIdentity.current(this, preferences)
        return PimSyncEngine(SafOperationStore(contentResolver, root, deviceId), deviceId)
    }

    /** Une seule opération à la fois : deux écritures simultanées de ce téléphone créeraient un conflit avec lui-même. */
    private fun <T> work(task: (PimSyncEngine) -> T, done: (T) -> Unit) {
        if (working) { toast("Une opération est déjà en cours, réessaie dans un instant."); return }
        working = true
        Thread({
            val outcome = runCatching { task(openEngine()) }
            runOnUiThread {
                working = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                outcome.onSuccess(done).onFailure { toast("Impossible : ${it.message ?: it.javaClass.simpleName}") }
            }
        }, "pimsync-calendars").start()
    }

    private fun syncAndToast(message: String) {
        PimSyncCalendar.requestSync()
        toast("$message Synchronisation demandée.")
    }

    // --- Formulaires ---

    /** [submit] renvoie un message d'erreur (le formulaire reste ouvert, la saisie est gardée) ou null. */
    private fun form(title: String, message: String?, action: String, vararg fields: EditText, submit: () -> String?) {
        val error = text("", 14f, UiKit.DANGER).apply { visibility = View.GONE; setPadding(0, dp(8), 0, 0) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22), dp(8), dp(22), 0)
                fields.forEach { addView(it, UiKit.matchWidth()) }
                addView(error)
            })
            .setPositiveButton(action, null)
            .setNegativeButton("Annuler", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val problem = submit()
            if (problem == null) dialog.dismiss() else { error.text = problem; error.visibility = View.VISIBLE }
        }
    }

    private fun field(hint: String, password: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setSingleLine(true)
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        private const val STATE_OPEN = "open_calendar"
        private const val REQUEST_CONTACTS = 60
    }
}
