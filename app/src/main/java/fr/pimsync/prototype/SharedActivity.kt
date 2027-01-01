package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.SnapshotStore
import fr.pimsync.prototype.UiKit.actionRow
import fr.pimsync.prototype.UiKit.activeIf
import fr.pimsync.prototype.UiKit.card
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.group
import fr.pimsync.prototype.UiKit.primaryButton
import fr.pimsync.prototype.UiKit.secondaryButton
import fr.pimsync.prototype.UiKit.sectionTitle
import fr.pimsync.prototype.UiKit.switchRow
import fr.pimsync.prototype.UiKit.text
import java.text.DateFormat
import java.util.Date

/** Écran « Partage avec mes proches » : dossier Commun, ce que je partage, ce que je reçois, mots de passe de modification. */
class SharedActivity : Activity() {
    private class Calendar(val def: CalendarDef, val mark: ShareMark)
    private class Member(val member: SharedMember, val contacts: Int, val calendars: List<SharedCalendar>)
    private class State(val identity: SharedIdentity?, val sharedContacts: Int, val calendars: List<Calendar>, val members: List<Member>, val problem: String?)

    private val preferences by lazy { getSharedPreferences("pimsync-prototype", MODE_PRIVATE) }
    private var state: State? = null
    private var working = false
    private lateinit var content: LinearLayout
    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // Fin d'une synchro : ce que les proches partagent a pu changer.
        if (key == CommonFolder.PREFERENCE_CONTACTS_RESULT + "_time" || key == CommonFolder.PREFERENCE_CALENDARS_RESULT + "_time") runOnUiThread { reload() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ContactImport.ready(this)) { toast(ContactImport.notReadyMessage); finish(); return }
        content = screen("Partage avec mes proches")
        content.addView(text("Lecture des dossiers…", 14f, UiKit.MUTED).apply { setPadding(dp(4), dp(12), 0, 0) })
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        preferences.registerOnSharedPreferenceChangeListener(listener)
        reload()
    }

    override fun onPause() {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
        super.onPause()
    }

    // --- Affichage ---

    private fun render(state: State) {
        content.removeAllViews()
        val tree = CommonFolder.tree(this)
        if (tree == null) { renderSetup(state); return }
        state.problem?.let { problem ->
            content.addView(card().apply { addView(text("Dossier Commun illisible : $problem", 15f, UiKit.WARN_TEXT)) }, UiKit.matchWidth(dp(6)))
        }

        val identity = state.identity
        if (identity == null) content.addView(card().apply {
            addView(text("Tu reçois ce que tes proches partagent", 16f, bold = true))
            addView(text("Donne ton prénom pour partager à ton tour.", 14f, UiKit.MUTED))
            addView(primaryButton("Commencer à partager") { askName(null) }, UiKit.matchWidth(dp(12)))
        }, UiKit.matchWidth(dp(6)))

        content.addView(sectionTitle("Je partage : mes contacts"))
        val some = identity != null && state.sharedContacts > 0
        content.addView(group(
            actionRow("Contacts partagés", if (state.sharedContacts == 0) "Aucun. Touche pour en choisir" else "${state.sharedContacts} contact(s). Qui peut voir : tous mes proches") {
                startActivity(Intent(this, SharedContactsActivity::class.java))
            }.activeIf(identity != null),
            editableRow(some, identity?.lock, "tes contacts partagés", ::saveContactLock),
            switchRow("Avec leurs notes", "Le champ « Note » de tous les contacts partagés", identity?.notes == true) { on ->
                changeIdentity(if (on) "Les notes seront partagées." else "Les notes ne sont plus partagées. Celles déjà envoyées restent dans l’historique du dossier.") { it.copy(notes = on) }
            }.activeIf(some)
        ), UiKit.matchWidth())
        content.addView(note("Partent aussi : photo, adresses, anniversaire. Ne partent jamais : libellés, favoris, fiche d’appel."))

        content.addView(sectionTitle("Je partage : mes agendas"))
        if (state.calendars.isEmpty()) content.addView(note("Active d’abord l’agenda dans l’onglet Agenda."))
        state.calendars.forEachIndexed { index, calendar -> content.addView(calendarGroup(calendar, identity != null), UiKit.matchWidth(if (index == 0) 0 else dp(8))) }
        content.addView(note("🔒 = agenda avec mot de passe. On l’ajoute ou le retire dans « Gérer les agendas », onglet Agenda."))

        content.addView(sectionTitle("Je reçois"))
        if (state.members.isEmpty()) content.addView(note("Rien pour l’instant. Tes proches doivent choisir le même dossier Commun dans leur PIMSync."))
        state.members.forEachIndexed { index, member -> content.addView(memberGroup(member), UiKit.matchWidth(if (index == 0) 0 else dp(8))) }
        val hidden = preferences.getStringSet(CommonFolder.PREFERENCE_HIDDEN, null).orEmpty()
        if (hidden.isNotEmpty()) content.addView(actionRow("Déjà dans tes contacts", "${hidden.size} fiche(s) reçue(s) non affichée(s)") {
            AlertDialog.Builder(this).setTitle("Fiches non affichées")
                .setMessage("Même numéro ou même e-mail qu’un contact que tu as déjà :\n\n" + hidden.sorted().joinToString("\n")).setPositiveButton("Fermer", null).show()
        }, UiKit.matchWidth(dp(8)))

        content.addView(sectionTitle("Réglages du partage"))
        content.addView(group(
            actionRow("Mon nom", if (identity == null) "Pas encore donné" else "${identity.name}, vu par tes proches") { askName(identity) },
            actionRow("Dossier Commun", UiKit.folderName(tree)) { chooseFolder() },
            actionRow("Dernière synchro", lastSummary()) {
                AlertDialog.Builder(this).setTitle("Dernière synchro du dossier Commun").setMessage(lastResults()).setPositiveButton("Fermer", null).show()
            }
        ), UiKit.matchWidth())
        content.addView(actionRow("Ranger le dossier Commun", "Renommer en « data » son sous-dossier « PIMSync-Commun »") {
            FolderTidy.ask(this, "Commun") { CommonFolder.files(this) }
        }.apply { visibility = android.view.View.GONE; FolderTidy.refresh(this@SharedActivity, this) { CommonFolder.files(this@SharedActivity) } }, UiKit.matchWidth(dp(8)))
        if (CommonFolder.waiting(this) > 0) {
            content.addView(secondaryButton("Republier depuis ce téléphone") { confirmRepublish() }, UiKit.matchWidth(dp(8)))
            content.addView(note("Ce téléphone attend des changements d’un autre de tes appareils. C’est normal quelques minutes. À utiliser seulement si ton dossier Personnel a été recréé."))
        }
        content.addView(secondaryButton("Ne plus utiliser Commun ici") { confirmForget() }.apply { setTextColor(UiKit.DANGER) }, UiKit.matchWidth(dp(8)))
    }

    /** Un interrupteur, le même partout ; grisé tant que rien n'est partagé. L'activer demande un mot de passe. */
    private fun editableRow(active: Boolean, lock: EditLock?, what: String, save: (EditLock?, String) -> Unit) =
        switchRow("Modifiable par mes proches", if (lock == null) "Qui peut modifier : moi uniquement" else "Qui peut modifier : moi, et ceux à qui j’ai donné le mot de passe", lock != null) { on ->
            if (on) newPassword(what, save) else save(null, "Tes proches ne peuvent plus modifier $what.")
        }.activeIf(active)

    private fun renderSetup(state: State) {
        content.addView(card().apply {
            addView(text("Un second dossier, pour tes proches", 17f, bold = true))
            addView(text("Ton dossier Personnel reste privé, entre tes appareils. Dans le dossier Commun n’arrive que ce que tu coches.\n\n" +
                "1. Dans Syncthing, crée un nouveau partage, à côté de ton dossier Personnel et pas dedans.\n" +
                "2. Partage-le avec tes proches. Ils installent PIMSync et choisissent leur propre dossier Personnel, puis ce dossier Commun.\n" +
                "3. Choisis-le ici, sur chacun de tes appareils.", 14f, UiKit.MUTED).apply { setPadding(0, dp(8), 0, 0) })
            addView(primaryButton("Choisir le dossier Commun") { chooseFolder() }, UiKit.matchWidth(dp(14)))
        }, UiKit.matchWidth(dp(6)))
        if (state.identity != null) content.addView(note("Tu partages déjà en tant que « ${state.identity.name} » depuis un autre appareil."))
    }

    private fun calendarGroup(calendar: Calendar, ready: Boolean): android.view.View {
        val def = calendar.def
        val shared = calendar.mark.covers(def)
        val lock = calendar.mark.lock
        if (def.isPrivate) return protectedGroup(def, shared, lock, ready)
        return group(
            switchRow(def.name, if (shared) "Partagé. Qui peut voir : tous mes proches" else "Non partagé", shared) { on ->
                mark(def.objectId, ShareMark(on, lock?.takeIf { !it.usesReadKey }), if (on) "Agenda « ${def.name} » partagé." else "Agenda « ${def.name} » retiré du partage.")
            }.activeIf(ready),
            editableRow(ready && shared, lock.takeIf { shared }, "l’agenda « ${def.name} »") { new, message -> mark(def.objectId, ShareMark(true, new), message) }
        )
    }

    /** Agenda avec mot de passe : il part chiffré, et le même mot de passe sert à le lire et, au choix, à le modifier. */
    private fun protectedGroup(def: CalendarDef, shared: Boolean, lock: EditLock?, ready: Boolean): android.view.View {
        val key = CalendarSettings.key(this, def)
        val editable = shared && lock != null
        val editableRow = switchRow("Modifiable par mes proches", if (editable) "Qui peut modifier : moi, et ceux qui ont le même mot de passe" else "Qui peut modifier : moi uniquement", editable) { on ->
            mark(def.objectId, ShareMark(true, if (on) SharedKeys.lockWith(key!!) else null, protected = true),
                if (on) "Tes proches qui ont le mot de passe peuvent modifier « ${def.name} »." else "« ${def.name} » est en lecture seule pour tes proches.")
        }.activeIf(ready && shared && key != null)
        val title = "🔒 ${def.name}"
        if (key == null) {
            fun enterPassword() = startActivity(Intent(this, CalendarManagerActivity::class.java))
            return group(actionRow(title, (if (shared) "Partagé" else "Non partagé") + ". Mot de passe à saisir sur ce téléphone") {
                if (!shared) enterPassword()
                else AlertDialog.Builder(this).setTitle("« ${def.name} » est partagé")
                    .setMessage("Son mot de passe n’est pas saisi sur ce téléphone. Tu peux le saisir dans « Gérer les agendas », ou arrêter le partage.")
                    .setPositiveButton("Gérer les agendas") { _, _ -> enterPassword() }
                    .setNeutralButton("Arrêter le partage") { _, _ -> mark(def.objectId, ShareMark(false), "Agenda « ${def.name} » retiré du partage.") }
                    .setNegativeButton("Annuler", null).show()
            }.activeIf(ready), editableRow)
        }
        return group(switchRow(title, if (shared) "Partagé. Qui peut voir : ceux qui ont son mot de passe" else "Non partagé", shared) { on ->
            if (!on) mark(def.objectId, ShareMark(false), "Agenda « ${def.name} » retiré du partage.")
            else AlertDialog.Builder(this).setTitle("Partager « ${def.name} » ?")
                .setMessage("L’agenda part chiffré. Tes proches voient seulement qu’un agenda protégé existe. Pour lire son nom et ses événements, " +
                    "ils saisissent une fois le mot de passe de cet agenda, que tu leur donnes.\n\nIls doivent avoir la même version de PIMSync que toi.")
                .setPositiveButton("Partager") { _, _ -> mark(def.objectId, ShareMark(true, null, protected = true), "Agenda « ${def.name} » partagé.") }
                .setNegativeButton("Annuler") { _, _ -> redraw() }.setOnCancelListener { redraw() }.show()
        }.activeIf(ready), editableRow)
    }

    /** Remet les interrupteurs dans leur état réel après une fenêtre annulée. */
    private fun redraw() { state?.let(::render) }

    private fun memberGroup(item: Member): android.view.View {
        val member = item.member
        val title = text("👤 ${member.name}", 16f, bold = true).apply { setPadding(dp(16), dp(12), dp(16), dp(12)) }
        val contacts = row("Contacts", if (item.contacts == 0) "Aucun contact partagé" else "${item.contacts} contact(s)", member.lock, "les contacts de ${member.name}").activeIf(item.contacts > 0)
        val calendars = item.calendars.map { if (it.isPrivate) protectedRow(it, member.name) else row("Agenda « ${it.name} »", "Visible sans mot de passe", it.lock, "l’agenda « ${it.name} »") }
        return group(title, contacts, *calendars.toTypedArray())
    }

    private fun row(title: String, detail: String, lock: EditLock?, what: String) = when {
        lock == null -> actionRow(title, "$detail · lecture seule") { toast("Lecture seule : seule la personne qui partage peut modifier.") }
        CommonFolder.editKey(this, lock) != null -> actionRow(title, "$detail · tu peux modifier") { toast("Mot de passe déjà saisi sur ce téléphone.") }
        else -> actionRow(title, "$detail · lecture seule. Pour modifier, touche et saisis le mot de passe") { unlock(what, lock) }
    }

    private fun protectedRow(calendar: SharedCalendar, from: String): android.view.View {
        val opened = CommonFolder.readKey(this, calendar)?.let(calendar::open)
            ?: return actionRow("🔒 Agenda protégé", "Touche pour saisir son mot de passe et le voir") { openProtected(calendar, from) }
        val editable = CommonFolder.editKey(this, calendar) != null
        return actionRow("🔒 Agenda « ${opened.name} »", if (editable) "Ouvert · tu peux modifier" else "Ouvert · lecture seule") {
            toast(if (editable) "Mot de passe déjà saisi sur ce téléphone." else "Lecture seule : $from n’a pas autorisé la modification.")
        }
    }

    private fun openProtected(calendar: SharedCalendar, from: String) {
        val password = field("Mot de passe", password = true)
        UiKit.form(this, "Ouvrir l’agenda protégé de $from", "Demande son mot de passe à $from. Tu ne le saisis qu’une fois sur ce téléphone.", "Valider", password) {
            val secret = password.text.toString()
            if (secret.isEmpty()) "Saisis le mot de passe."
            else {
                work("Vérification du mot de passe…", { runCatching { CalendarCrypto.deriveKey(secret, calendar.salt) }.getOrNull()?.takeIf { calendar.open(it) != null } }) { key ->
                    if (key == null) toast("Mot de passe incorrect.")
                    else { CommonFolder.saveReadKey(this, calendar, key); CommonFolder.requestSync(this); toast("Agenda ouvert. Il va apparaître sur ce téléphone."); reload() }
                }
                null
            }
        }
    }

    private fun lastSummary(): String {
        val keys = listOf(CommonFolder.PREFERENCE_CONTACTS_RESULT, CommonFolder.PREFERENCE_CALENDARS_RESULT).filter { preferences.getString(it, null) != null }
        if (keys.isEmpty()) return "Pas encore synchronisé"
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(keys.maxOf { preferences.getLong(it + "_time", 0L) }))
        return if (keys.all { preferences.getString(it, null)!!.startsWith("Réussite") }) "Réussie, $time" else "Échec, $time. Touche pour voir pourquoi"
    }

    private fun lastResults(): String = listOf("Contacts" to CommonFolder.PREFERENCE_CONTACTS_RESULT, "Agendas" to CommonFolder.PREFERENCE_CALENDARS_RESULT).mapNotNull { (label, key) ->
        val time = preferences.getLong(key + "_time", 0L)
        preferences.getString(key, null)?.let { "$label, ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))}\n$it" }
    }.joinToString("\n\n").ifEmpty { "Pas encore synchronisé." }

    private fun note(value: String) = text(value, 13f, UiKit.MUTED).apply { setPadding(dp(4), dp(8), dp(4), 0) }

    // --- Dossier ---

    @Suppress("DEPRECATION")
    private fun chooseFolder() = FolderTidy.explain(this, "Commun", "Ce dossier est partagé avec tes proches dans Syncthing. Il doit être à part de ton dossier Personnel.") {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_TREE)
    }

    @Deprecated("Réponse du sélecteur de dossier")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val chosen = data?.data
        if (requestCode != REQUEST_TREE || resultCode != RESULT_OK || chosen == null) return
        val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        work("Vérification du dossier…", {
            contentResolver.takePersistableUriPermission(chosen, flags)
            CommonFolder.problem(this, chosen, preferences.getString("tree_uri", null)?.let(Uri::parse))
        }) { problem ->
            if (problem != null) { AlertDialog.Builder(this).setTitle("Dossier refusé").setMessage(problem).setPositiveButton("Fermer", null).show(); return@work }
            val root = DocumentFile.fromTreeUri(this, chosen)
            FolderTidy.confirmIfBusy(this, root?.let { SafOperationStore(this, it, "", SafOperationStore.COMMON) }, ::chooseFolder) {
                CommonFolder.use(this, chosen)
                toast("Dossier Commun choisi. Synchronisation demandée.")
                if (state?.identity == null) askName(null)
                reload()
            }
        }
    }

    private fun confirmForget() {
        AlertDialog.Builder(this).setTitle("Ne plus utiliser Commun sur ce téléphone ?")
            .setMessage("Les contacts et agendas reçus disparaissent de ce téléphone. Rien n’est effacé dans le dossier.\n\n" +
                "Ce que tu partages reste visible par tes proches. Pour l’arrêter, décoche-le d’abord et attends la synchro.")
            .setPositiveButton("Ne plus utiliser") { _, _ -> work("Retrait du dossier Commun…", { JournalLock.write { CommonFolder.forget(this) } }) { reload() } }
            .setNegativeButton("Annuler", null).show()
    }

    private fun confirmRepublish() {
        AlertDialog.Builder(this).setTitle("Republier depuis ce téléphone ?")
            .setMessage("Ce que ce téléphone connaît remplacera ce que tes proches voient de toi. " +
                "Si un autre de tes appareils a des changements plus récents, synchronise-les d’abord.")
            .setPositiveButton("Republier") { _, _ -> CommonFolder.republish(this); toast("Synchronisation demandée.") }
            .setNegativeButton("Annuler", null).show()
    }

    // --- Identité et partage ---

    private fun askName(identity: SharedIdentity?) {
        val name = field("Ton prénom").apply { setText(identity?.name.orEmpty()); setSelection(text.length) }
        UiKit.form(this, "Ton nom pour tes proches", "Il s’affiche à côté de ce que tu partages.", "Enregistrer", name) {
            val label = name.text.toString().trim()
            if (label.isEmpty()) "Donne un nom."
            else {
                changeIdentity("Nom enregistré.") { it.copy(name = label) }
                null
            }
        }
    }

    /** Relit toujours l'identité avant d'écrire : un autre appareil a pu la créer entre-temps. */
    private fun changeIdentity(message: String, change: (SharedIdentity) -> SharedIdentity) = write("Enregistrement…", { engine ->
        val before = SharedIdentity.read(engine)
        val after = change(before ?: SharedIdentity(SharedKeys.generate(), ""))
        if (after != before) engine.upsert(SharedIds.IDENTITY, after.encode())
    }, message)

    private fun saveContactLock(lock: EditLock?, message: String) = changeIdentity(message) { it.copy(lock = lock) }

    private fun mark(personalId: String, mark: ShareMark, message: String) =
        write("Enregistrement…", { engine -> engine.upsert(ShareMark.id(personalId), mark.encode()) }, message)

    private fun newPassword(what: String, save: (EditLock?, String) -> Unit) {
        val password = field("Mot de passe", password = true)
        val confirm = field("Confirmer le mot de passe", password = true)
        UiKit.form(this, "Autoriser la modification", "Avec ce mot de passe, tes proches pourront modifier $what. Leurs changements reviennent aussi chez toi. " +
            "Donne-le leur de vive voix ou par message. Il ne cache rien : sans lui, ils voient quand même tout.", "Enregistrer", password, confirm) {
            val secret = password.text.toString()
            when {
                secret.length < SharedKeys.MIN_PASSWORD -> "Au moins ${SharedKeys.MIN_PASSWORD} caractères."
                secret != confirm.text.toString() -> "Les deux mots de passe sont différents."
                else -> { work("Préparation du mot de passe…", { SharedKeys.lock(secret) }) { save(it, "Mot de passe enregistré.") }; null }
            }
        }.setOnDismissListener { redraw() }
    }

    private fun unlock(what: String, lock: EditLock) {
        val password = field("Mot de passe", password = true)
        UiKit.form(this, "Modifier $what", "Demande le mot de passe de modification à la personne qui partage.", "Valider", password) {
            val secret = password.text.toString()
            if (secret.isEmpty()) "Saisis le mot de passe."
            else {
                work("Vérification du mot de passe…", { SharedKeys.unlock(lock, secret) }) { keys ->
                    if (keys == null) toast("Mot de passe incorrect.")
                    else { CommonFolder.saveEditKey(this, keys); CommonFolder.requestSync(this); toast("Tu peux maintenant modifier $what."); reload() }
                }
                null
            }
        }
    }

    // --- Journaux ---

    private fun reload() = work("Lecture des dossiers…", ::load) { state = it; render(it) }

    private fun load(): State = JournalLock.write {
        val engine = openPersonal(this)
        val all = engine.inspectAll().associateBy { it.objectId }
        val defs = (listOf(CalendarDefs.DEFAULT_ID) + all.keys.filter { it.startsWith(CalendarDefs.PREFIX) }).distinct().mapNotNull { CalendarDefs.current(it, all[it]) }
        var problem: String? = null
        val session = try { CommonFolder.open(this, engine) } catch (error: Exception) { problem = error.message ?: error.javaClass.simpleName; null }
        val contacts = session?.inbox?.contacts().orEmpty().keys.groupingBy(SharedIds::ownerOf).eachCount()
        State(
            identity = session?.identity ?: SharedIdentity.read(engine),
            sharedContacts = SharedContactsActivity.shared(all).size,
            calendars = if (PimSyncCalendar.ready(this)) defs.map { Calendar(it, ShareMark.of(all[ShareMark.id(it.objectId)])) } else emptyList(),
            members = session?.inbox?.members?.values.orEmpty().sortedBy { it.name.lowercase() }.map { member ->
                Member(member, contacts[member.owner] ?: 0, session!!.inbox.calendars.values.filter { SharedIds.ownerOf(it.id) == member.owner })
            },
            problem = problem
        )
    }

    private fun write(label: String, task: (PimSyncEngine) -> Unit, message: String) = work(label, { JournalLock.write { task(openPersonal(this)) } }) {
        CommonFolder.requestSync(this)
        toast(message)
        reload()
    }

    private fun <T> work(label: String, task: () -> T, done: (T) -> Unit) {
        if (working) { content.postDelayed({ if (!isDestroyed) work(label, task, done) }, 200L); return }
        working = true
        Busy.thread("pimsync-commun", label) {
            val outcome = runCatching(task)
            runOnUiThread {
                working = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                outcome.onSuccess(done).onFailure { toast("Impossible : ${it.message ?: it.javaClass.simpleName}"); state?.let(::render) }
            }
        }
    }

    private fun field(hint: String, password: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setSingleLine(true)
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQUEST_TREE = 70

        /** Journal Personnel, lu une fois pour l'action en cours. */
        fun openPersonal(activity: Activity): PimSyncEngine {
            val preferences = activity.getSharedPreferences("pimsync-prototype", MODE_PRIVATE)
            val root = preferences.getString("tree_uri", null)?.let { DocumentFile.fromTreeUri(activity, Uri.parse(it)) }?.takeIf { it.canRead() && it.canWrite() }
                ?: error("le dossier Personnel n’est pas accessible.")
            val device = DeviceIdentity.current(activity, preferences)
            return PimSyncEngine(SnapshotStore(SafOperationStore(activity, root, device)), device)
        }

        /** Titre, retour, barre d'activité et contenu défilant ; renvoie le contenu. */
        fun Activity.screen(label: String, scroll: Boolean = true): LinearLayout {
            window.statusBarColor = UiKit.GROUND
            val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(UiKit.GROUND) }
            setContentView(root)
            if (Build.VERSION.SDK_INT >= 35) root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            root.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(16), dp(4))
                addView(Button(context).apply {
                    text = "←"
                    textSize = 22f
                    contentDescription = "Retour"
                    background = null
                    setTextColor(UiKit.TEXT)
                    setOnClickListener { finish() }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                addView(text(label, 20f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
            root.addView(BusyBar(this), UiKit.matchWidth())
            val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(if (scroll) 24 else 12)) }
            root.addView(if (scroll) ScrollView(this).apply { addView(content) } else content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            return content
        }
    }
}
