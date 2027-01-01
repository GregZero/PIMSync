package fr.pimsync.prototype

import android.accounts.AccountManager
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract.RawContacts
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine
import java.util.UUID

/** Dossier Commun, partagé avec les proches : choix du dossier, réglages de ce téléphone et synchro après celle de Personnel. */
object CommonFolder {
    private const val PREFERENCE_TREE = "commun_tree_uri"
    private const val PREFERENCE_DEVICE = "commun_device_id"
    private const val PREFERENCE_REPUBLISH = "commun_republish"
    private const val KEY_PREFIX = "commun_edit_"
    private const val READ_PREFIX = "commun_read_"
    const val PREFERENCE_CONTACTS_RESULT = "commun_contacts_result"
    const val PREFERENCE_CALENDARS_RESULT = "commun_calendars_result"
    const val PREFERENCE_HIDDEN = "commun_hidden_names"
    private const val PREFERENCE_WAITING = "commun_waiting_"
    private const val TAG = "PimSyncCommun"

    private fun prefs(context: Context) = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)

    fun tree(context: Context): Uri? = prefs(context).getString(PREFERENCE_TREE, null)?.let(Uri::parse)

    /** Raison de refuser [chosen], ou null. Commun et Personnel ne doivent être ni le même dossier, ni l'un dans l'autre. */
    fun problem(context: Context, chosen: Uri, personal: Uri?): String? {
        if (personal != null && overlaps(chosen, personal))
            return "Ce dossier touche à ton dossier Personnel : tes proches recevraient tout. Choisis un dossier à part."
        val root = DocumentFile.fromTreeUri(context, chosen)
        if (root == null || !root.canRead() || !root.canWrite()) return "Ce dossier n’est pas accessible en lecture et écriture."
        if (SafOperationStore(context, root, "", SafOperationStore.COMMON).holdsOtherKind()) return "Ce dossier contient déjà un journal Personnel. Choisis un autre dossier pour Commun."
        return null
    }

    /** Journal de Commun de ce téléphone, ou null si aucun dossier n'est choisi. */
    fun files(context: Context): SafOperationStore? = tree(context)?.let { DocumentFile.fromTreeUri(context, it) }
        ?.let { SafOperationStore(context, it, deviceId(context), SafOperationStore.COMMON) }

    fun overlaps(a: Uri, b: Uri): Boolean {
        if (a.authority != b.authority) return false
        val first = DocumentsContract.getTreeDocumentId(a).trimEnd('/')
        val second = DocumentsContract.getTreeDocumentId(b).trimEnd('/')
        fun inside(child: String, parent: String) = child == parent || child.startsWith(if (parent.endsWith(":")) parent else "$parent/")
        return inside(first, second) || inside(second, first)
    }

    fun use(context: Context, tree: Uri) {
        prefs(context).edit().putString(PREFERENCE_TREE, tree.toString()).apply()
        ensureAccount(context)
        requestSync(context)
    }

    /** Ce téléphone n'utilise plus Commun : les fiches et agendas reçus partent avec leur compte. Rien ne change ailleurs. */
    fun forget(context: Context) {
        prefs(context).edit().apply {
            listOf(PREFERENCE_TREE, PREFERENCE_CONTACTS_RESULT, PREFERENCE_CALENDARS_RESULT, PREFERENCE_HIDDEN).forEach(::remove)
            prefs(context).all.keys.filter { it.startsWith(PREFERENCE_WAITING) || it.startsWith(KEY_PREFIX) || it.startsWith(READ_PREFIX) }.forEach(::remove)
        }.apply()
        if (android.os.Build.VERSION.SDK_INT >= 22) listOf(PimSyncAccount.common(), PimSyncAccount.legacyCommon())
            .forEach { AccountManager.get(context).removeAccountExplicitly(it) }
    }

    private fun hasLegacyAccount(context: Context) = PimSyncAccount.legacyCommon().let { old ->
        AccountManager.get(context).getAccountsByType(old.type).any { it.name == old.name }
    }

    /**
     * Retire l'ancien compte Commun (jusqu'à la 0.4.68) une fois vidé par les synchros des contacts et de l'agenda.
     * Au moindre doute, ou s'il y reste une fiche ou un agenda, il est gardé jusqu'à la synchro suivante.
     */
    fun dropLegacyAccount(context: Context) {
        if (android.os.Build.VERSION.SDK_INT < 22 || !hasLegacyAccount(context)) return
        val account = PimSyncAccount.legacyCommon()
        fun holds(uri: Uri, name: String, type: String) = runCatching {
            context.contentResolver.query(uri, arrayOf("_id"), "$name = ? AND $type = ?", arrayOf(account.name, account.type), null)!!.use { it.count > 0 }
        }.getOrDefault(true)
        val calendars = prefs(context).getBoolean(PimSyncCalendar.PREFERENCE_ENABLED, false) &&
            holds(CalendarContract.Calendars.CONTENT_URI, CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.ACCOUNT_TYPE)
        if (calendars || holds(RawContacts.CONTENT_URI, RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE)) return
        AccountManager.get(context).removeAccountExplicitly(account)
    }

    private fun ensureAccount(context: Context) {
        val account = PimSyncAccount.common()
        if (!AccountManager.get(context).addAccountExplicitly(account, null, null)) return
        listOf(PimSyncAccount.AUTHORITY, CalendarContract.AUTHORITY).forEach {
            ContentResolver.setIsSyncable(account, it, 1)
            ContentResolver.setSyncAutomatically(account, it, true)
        }
    }

    fun requestSync(context: Context) {
        if (prefs(context).getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)) PimSyncSchedule.requestNow()
        PimSyncSchedule.requestCalendarNow(context)
    }

    // --- Mots de passe saisis sur ce téléphone ---

    fun editKey(context: Context, lock: EditLock?): SharedKeys.Pair? = lock?.let {
        prefs(context).getString(KEY_PREFIX + SharedKeys.ownerId(it.publicKey), null)?.let { key -> SharedKeys.Pair(it.publicKey, key) }
    }

    fun saveEditKey(context: Context, keys: SharedKeys.Pair) =
        prefs(context).edit().putString(KEY_PREFIX + SharedKeys.ownerId(keys.publicKey), keys.privateKey).apply()

    /** Clé d'un agenda protégé reçu. Null si son mot de passe n'a pas été saisi ici, ou s'il a changé depuis. */
    fun readKey(context: Context, calendar: SharedCalendar): ByteArray? = prefs(context).getString(READ_PREFIX + calendar.id, null)
        ?.let { runCatching { CalendarCrypto.keyFromText(it) }.getOrNull() }?.takeIf(calendar::accepts)

    fun saveReadKey(context: Context, calendar: SharedCalendar, key: ByteArray) =
        prefs(context).edit().putString(READ_PREFIX + calendar.id, CalendarCrypto.keyToText(key)).apply()

    fun editKey(context: Context, calendar: SharedCalendar): SharedKeys.Pair? = calendar.lock?.let { lock ->
        if (calendar.isPrivate) readKey(context, calendar)?.let { SharedKeys.unlockWith(lock, it) } else editKey(context, lock)
    }

    // --- Lecture du dossier ---

    /** Nom de ce téléphone dans Commun, tiré au hasard : deux personnes ne peuvent pas avoir le même, et il ne dit rien aux autres. */
    @Synchronized
    private fun deviceId(context: Context): String = prefs(context).getString(PREFERENCE_DEVICE, null)
        ?: ("c-" + UUID.randomUUID().toString().replace("-", "")).also { prefs(context).edit().putString(PREFERENCE_DEVICE, it).apply() }

    class Session(val journal: SharedJournal, val engine: PimSyncEngine, val inbox: SharedInbox, val identity: SharedIdentity?)

    /** Bloquant. Null si aucun dossier Commun n'est choisi sur ce téléphone. */
    fun open(context: Context, personal: PimSyncEngine): Session? {
        val root = tree(context)?.let { DocumentFile.fromTreeUri(context, it) } ?: return null
        check(root.canRead() && root.canWrite()) { "le dossier Commun n’est pas accessible." }
        val identity = SharedIdentity.read(personal)
        // Sans identité, on peut lire et modifier avec un mot de passe, mais rien partager.
        val device = deviceId(context)
        val journal = SharedJournal(SafOperationStore(context, root, device, SafOperationStore.COMMON))
        return Session(journal, PimSyncEngine(journal, device), SharedInbox(journal, identity), identity)
    }

    // --- Synchro ---

    /** Renvoie vrai si Personnel a changé. N'échoue jamais : le compte-rendu est noté à part. */
    fun syncContacts(context: Context, personal: PimSyncEngine, files: SafOperationStore): Boolean = guarded(context, PREFERENCE_CONTACTS_RESULT) {
        val session = open(context, personal) ?: return@guarded null
        ensureAccount(context)
        val adapter = PimSyncContactsSyncAdapter(context, PimSyncAccount.common())
        var changed = false
        fun received() = session.inbox.contacts().mapValues { (id, operation) ->
            val member = session.inbox.members.getValue(SharedIds.ownerOf(id))
            val readOnly = member.lock == null || session.journal.isReadOnly(id)
            PimSyncContactsSyncAdapter.Received(operation, member.name, if (readOnly) null else editKey(context, member.lock), readOnly)
        }
        fun adopt(created: PimSyncContactsSyncAdapter.ReadContact) {
            // Contact créé par l'utilisateur dans le compte Commun : il devient le sien. Il n'est pas partagé sans sa case.
            created.blobs.values.forEach(files::writeBlob)
            val id = PimSyncObjects.CONTACT_PREFIX + UUID.randomUUID()
            personal.upsert(id, VCardCodec.encode(created.card))
            changed = true
        }
        // Ancien compte Commun : ses modifications partent, puis ses fiches laissent la place à celles du nouveau compte.
        if (hasLegacyAccount(context)) PimSyncContactsSyncAdapter(context, PimSyncAccount.legacyCommon()).apply {
            LostEditNotifier.show(context, uploadReceived(session.journal, session.engine, received(), ::adopt))
            showReceived(emptyMap())
        }
        LostEditNotifier.show(context, adapter.uploadReceived(session.journal, session.engine, received(), ::adopt))
        val publisher = publisher(context, personal, session)
        publisher?.contacts()
        val all = received()
        val own = personal.inspectAll().filter { PimSyncObjects.isContact(it.objectId) }.mapNotNull { inspection ->
            (inspection.state as? ObjectState.Current)?.let { SharedDuplicates.keys(ContactPayload.read(it.operation, inspection.history)) }
        }
        val cards = all.mapValues { VCardCodec.decode(it.value.operation.payload.orEmpty()) }
        val (shown, hidden) = SharedDuplicates.split(own, cards.map { (id, card) -> id to SharedDuplicates.keys(card) })
        adapter.showReceived(shown.associateWith(all::getValue))
        prefs(context).edit().putStringSet(PREFERENCE_HIDDEN, hidden.map { cards.getValue(it).displayName.ifBlank { "Sans nom" } + " (${all.getValue(it).from})" }.toSet()).apply()
        report(context, PREFERENCE_CONTACTS_RESULT, "${shown.size} contact(s) reçu(s)" + if (hidden.isEmpty()) "" else ", ${hidden.size} déjà dans tes contacts", session, publisher)
        changed || (publisher?.imported ?: 0) > 0
    }

    fun syncCalendars(context: Context, personal: PimSyncEngine): Boolean = guarded(context, PREFERENCE_CALENDARS_RESULT) {
        val session = open(context, personal) ?: return@guarded null
        ensureAccount(context)
        if (hasLegacyAccount(context)) SharedCalendarSync(context, session, PimSyncAccount.legacyCommon()).leave()
        val received = SharedCalendarSync(context, session)
        received.upload()
        val publisher = publisher(context, personal, session)
        // Le nom suffit ici : un nouveau mot de passe des contacts attend que leurs modifications soient reçues.
        if (publisher?.hasMember() == false) publisher.member()
        publisher?.calendars()
        val shown = received.show()
        val locked = session.inbox.calendars.size - shown
        report(context, PREFERENCE_CALENDARS_RESULT, "$shown agenda(s) reçu(s)" + if (locked == 0) "" else ", $locked protégé(s) à ouvrir avec leur mot de passe", session, publisher)
        (publisher?.imported ?: 0) > 0
    }

    private fun publisher(context: Context, personal: PimSyncEngine, session: Session) = session.identity?.let {
        SharedPublisher(personal, session.journal, session.engine, it, force = System.currentTimeMillis() < prefs(context).getLong(PREFERENCE_REPUBLISH, 0L),
            calendarKey = { def -> CalendarSettings.key(context, def) })
    }

    private fun guarded(context: Context, result: String, work: () -> Boolean?): Boolean = try {
        work() ?: false
    } catch (error: Exception) {
        Log.e(TAG, "Synchronisation du dossier Commun impossible", error)
        note(context, result, "Échec — ${error.message ?: error.javaClass.simpleName}")
        // Une modification a pu être ramenée avant l'erreur.
        true
    }

    private fun report(context: Context, result: String, received: String, session: Session, publisher: SharedPublisher?) {
        val waiting = publisher?.waiting ?: 0
        prefs(context).edit().putInt(PREFERENCE_WAITING + result, waiting).apply()
        note(context, result, "Réussite — $received" +
            (publisher?.imported?.takeIf { it > 0 }?.let { ", $it modification(s) de tes proches" } ?: "") +
            (if (waiting > 0) ", $waiting élément(s) en attente de ton dossier Personnel" else "") +
            (if (session.journal.unreadable > 0) ", ${session.journal.unreadable} fichier(s) pas encore complet(s)" else "") + ".")
    }

    private fun note(context: Context, result: String, text: String) = prefs(context).edit()
        .putString(result, text).putLong(result + "_time", System.currentTimeMillis()).apply()

    fun waiting(context: Context): Int = listOf(PREFERENCE_CONTACTS_RESULT, PREFERENCE_CALENDARS_RESULT).sumOf { prefs(context).getInt(PREFERENCE_WAITING + it, 0) }

    /** Personnel a été recréé ou restauré : les synchros des dix prochaines minutes n'attendent plus les anciennes opérations. */
    fun republish(context: Context) {
        prefs(context).edit().putLong(PREFERENCE_REPUBLISH, System.currentTimeMillis() + 10L * 60L * 1000L).apply()
        requestSync(context)
    }
}
