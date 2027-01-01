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
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.SnapshotStore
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
    /** [unfinished] : événements encore en clair d'un agenda privé, ou encore chiffrés d'un agenda sans mot de passe. */
    private data class Item(val def: CalendarDef, val unfinished: Int)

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
        root.addView(BusyBar(this), UiKit.matchWidth())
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
        content.addView(sectionTitle("Mes agendas"))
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
        background = UiKit.rowRipple()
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
            !def.isPrivate && item.unfinished > 0 -> {
                if (CalendarSettings.key(this, def.objectId) != null) {
                    content.addView(secondaryButton("Terminer le retrait (${item.unfinished} événement(s) chiffré(s))") { removePassword(def) }, UiKit.matchWidth())
                    content.addView(note("Un autre appareil a encore envoyé des événements chiffrés avec l’ancien mot de passe."))
                } else content.addView(note("${item.unfinished} événement(s) encore chiffré(s) avec l’ancien mot de passe. " +
                    "Termine le retrait depuis un téléphone où il avait été saisi."))
            }
            !def.isPrivate -> {
                content.addView(secondaryButton("Ajouter un mot de passe") { protect(def) }, UiKit.matchWidth())
                content.addView(note("Sans mot de passe, le contenu est lisible dans le dossier partagé."))
            }
            isLocked(def) -> content.addView(note("Le contenu de cet agenda est chiffré."))
            else -> {
                if (item.unfinished > 0) content.addView(
                    secondaryButton("Terminer le chiffrement (${item.unfinished} événement(s) en clair)") { finishProtection(def) }, UiKit.matchWidth())
                content.addView(secondaryButton("Verrouiller sur ce téléphone") { forget(def) },
                    UiKit.matchWidth(if (item.unfinished > 0) dp(8) else 0))
                content.addView(note("L’agenda disparaît de ce téléphone jusqu’à ce que tu ressaisisses le mot de passe. Utile avant de prêter le téléphone. Rien ne change sur les autres appareils."))
                content.addView(secondaryButton("Retirer le mot de passe partout") { confirmRemovePassword(def) }, UiKit.matchWidth(dp(14)))
                content.addView(note("Le contenu est chiffré dans le dossier partagé. Sans mot de passe, il y redevient lisible."))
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
        background = UiKit.rowRipple()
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

    private fun isLocked(def: CalendarDef) = def.isPrivate && CalendarSettings.key(this, def) == null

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
                    work("Création de l’agenda…", { engine ->
                        val id = CalendarDefs.PREFIX + UUID.randomUUID()
                        var def = CalendarDef(id, label, CalendarDefs.COLORS[(label.hashCode() and 0x7fffffff) % CalendarDefs.COLORS.size].second)
                        if (secret.isNotEmpty()) CalendarProtection.withPassword(def, secret).let { (secured, key) ->
                            def = secured
                            CalendarSettings.setKey(this, id, key)
                        }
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
                work("Vérification du mot de passe…", { CalendarCrypto.deriveKey(secret, def.salt).takeIf { CalendarCrypto.matches(it, def.check) } }) { key ->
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
            .setMessage("L’agenda disparaîtra des applications de ce téléphone jusqu’à ce que tu ressaisisses son mot de passe. Rien ne change sur tes autres appareils.")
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
                "S’il est partagé avec tes proches, il le reste, chiffré : ils devront saisir ce mot de passe.\n\n" +
                "Un mot de passe oublié ne se récupère pas.",
            "Protéger", password, confirm) {
            val secret = password.text.toString()
            when {
                secret.isEmpty() -> "Saisis un mot de passe."
                secret != confirm.text.toString() -> "Les deux mots de passe sont différents."
                else -> {
                    work("Chiffrement en cours, garde PIMSync ouvert…", { engine ->
                        checkNoPendingChanges(def.objectId)
                        CalendarProtection.protect(engine, def, secret) { key -> CalendarSettings.setKey(this, def.objectId, key) }
                    }) { count -> syncAndToast("Agenda protégé, $count événement(s) chiffré(s)."); reload() }
                    null
                }
            }
        }
    }

    private fun finishProtection(def: CalendarDef) {
        val key = CalendarSettings.key(this, def) ?: return
        work("Chiffrement en cours, garde PIMSync ouvert…", { engine ->
            checkNoPendingChanges(def.objectId)
            CalendarProtection.encryptEvents(engine, def.objectId, key)
        }) { count ->
            syncAndToast("$count événement(s) chiffré(s)."); reload()
        }
    }

    private fun confirmRemovePassword(def: CalendarDef) {
        AlertDialog.Builder(this)
            .setTitle("Retirer le mot de passe de « ${def.name} » ?")
            .setMessage("Tous ses événements redeviendront lisibles par toute personne qui a accès au dossier partagé.\n\n" +
                "L’agenda s’affichera sur tous tes appareils sans mot de passe, sauf là où tu l’as masqué.\n\n" +
                "S’il est partagé avec tes proches, le partage s’arrête. Tu pourras le partager à nouveau, sans mot de passe.\n\n" +
                "Tu pourras remettre un mot de passe, mais ce qui aura été écrit en clair restera lisible dans les anciens fichiers du dossier.")
            .setPositiveButton("Retirer") { _, _ -> removePassword(def) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun removePassword(def: CalendarDef) {
        // La clé reste sur le téléphone : elle sert si un autre appareil envoie encore un événement chiffré.
        val key = CalendarSettings.key(this, def.objectId) ?: return
        work("Retrait du mot de passe, garde PIMSync ouvert…", { engine ->
            checkNoPendingChanges(def.objectId)
            CalendarProtection.unprotect(engine, def, key)
        }) { result ->
            val left = if (result.unreadable > 0) " ${result.unreadable} événement(s) illisible(s) laissé(s) chiffré(s)." else ""
            syncAndToast("Mot de passe retiré, ${result.decrypted} événement(s) déchiffré(s).$left"); reload()
        }
    }

    /** Une modification locale pas encore envoyée se croiserait avec le chiffrement et créerait un conflit. */
    private fun checkNoPendingChanges(defId: String) {
        check(!ContentResolver.isSyncActive(PimSyncAccount.account(), CalendarContract.AUTHORITY)) {
            "une synchronisation est en cours, réessaie dans un instant."
        }
        val pending = PimSyncCalendar.ourCalendars(this).entries.firstOrNull { it.value == PimSyncCalendar.androidName(defId) }
            ?.let { PimSyncCalendar.hasPendingChanges(this, it.key) } ?: false
        check(!pending) { "des modifications attendent d’être envoyées. Synchronise l’agenda, puis recommence." }
    }

    private fun confirmDelete(def: CalendarDef) {
        AlertDialog.Builder(this)
            .setTitle("Supprimer « ${def.name} » ?")
            .setMessage("L’agenda et tous ses événements disparaîtront de tous les appareils après synchronisation. L’historique reste dans le journal PIMSync.")
            .setPositiveButton("Supprimer") { _, _ ->
                work("Suppression de l’agenda…", { engine ->
                    // On supprime d'abord ses événements, puis l'agenda lui-même.
                    engine.inspectAll().filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }.forEach { inspection ->
                        if (CalendarProtection.payloads(inspection).any { EventPayload.calendarOf(it) == def.objectId }) engine.delete(inspection.objectId)
                    }
                    engine.delete(def.objectId)
                }) { syncAndToast("Agenda « ${def.name} » supprimé."); openId = null; reload() }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun save(def: CalendarDef, message: String) {
        work("Enregistrement…", { engine -> engine.upsert(def.objectId, CalendarDefs.encode(def)) }) { syncAndToast(message); reload() }
    }

    // --- Journal ---

    private fun reload() = work("Lecture des agendas…", ::load, writes = false) { items = it; render() }

    private fun load(engine: PimSyncEngine): List<Item> {
        val defs = linkedMapOf(CalendarDefs.DEFAULT_ID to CalendarDefs.default())
        val all = engine.inspectAll()
        all.filter { it.objectId.startsWith(CalendarDefs.PREFIX) }.forEach { inspection ->
            if (inspection.state is ObjectState.Deleted) defs.remove(inspection.objectId)
            else CalendarProtection.payloads(inspection).firstNotNullOfOrNull { runCatching { CalendarDefs.decode(inspection.objectId, it) }.getOrNull() }
                ?.let { defs[it.objectId] = it }
        }
        return defs.values.map { Item(it, (if (it.isPrivate) CalendarProtection.clearEvents(all, it.objectId) else CalendarProtection.encryptedEvents(all, it.objectId)).size) }
    }

    private fun openEngine(): PimSyncEngine {
        val treeUri = preferences.getString("tree_uri", null)?.let(Uri::parse)
            ?: error("choisis d’abord le dossier PIMSync partagé dans Réglages.")
        val root = DocumentFile.fromTreeUri(this, treeUri)?.takeIf { it.canRead() && it.canWrite() }
            ?: error("le dossier PIMSync partagé n’est pas accessible.")
        val deviceId = DeviceIdentity.current(this, preferences)
        return PimSyncEngine(SnapshotStore(SafOperationStore(this, root, deviceId)), deviceId)
    }

    /** Une seule opération à la fois : deux écritures simultanées de ce téléphone créeraient un conflit avec lui-même. */
    private fun <T> work(label: String, task: (PimSyncEngine) -> T, writes: Boolean = true, done: (T) -> Unit) {
        if (working) { toast("Une opération est déjà en cours, réessaie dans un instant."); return }
        working = true
        Busy.thread("pimsync-calendars", label) {
            val outcome = runCatching { if (writes) JournalLock.write { task(openEngine()) } else task(openEngine()) }
            runOnUiThread {
                working = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                outcome.onSuccess(done).onFailure { toast("Impossible : ${it.message ?: it.javaClass.simpleName}") }
            }
        }
    }

    private fun syncAndToast(message: String) {
        PimSyncCalendar.requestSync()
        toast("$message Synchronisation demandée.")
    }

    // --- Formulaires ---

    private fun form(title: String, message: String?, action: String, vararg fields: EditText, submit: () -> String?) =
        UiKit.form(this, title, message, action, *fields, submit = submit)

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
