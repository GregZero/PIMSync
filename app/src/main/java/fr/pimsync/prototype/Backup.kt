package fr.pimsync.prototype

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.SnapshotStore
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Sauvegarde : une archive datée par exécution dans le dossier choisi, les [KEPT] dernières de cet appareil sont gardées.
 * Elle part après une synchro, une fois par période, ou à la demande, avec le contenu choisi dans [BackupSources].
 */
object Backup {
    const val PREFERENCE_DAYS = "export_auto_days"
    const val PREFERENCE_TREE = "export_auto_tree"
    const val PREFERENCE_LAST_RESULT = "backup_last_result"
    const val PREFERENCE_LAST_TIME = "backup_last_time"
    private const val PREFERENCE_LAST_SUCCESS = "backup_last_success"
    private const val PREFERENCE_PASSWORD = "backup_password_sealed"
    private const val RETRY_MILLIS = 6L * 60L * 60L * 1000L
    const val KEPT = 5
    private const val MODE_PREFIX = "calendar_mode_"
    private const val KEY_PREFIX = "calendar_key_"
    /** Réglages repris par une restauration. Ni le nom de l'appareil (unique par téléphone), ni les dossiers (autorisation Android). */
    private val SETTINGS = setOf(PimSyncSchedule.PREFERENCE_PERIOD_MINUTES, ContactExport.PREFERENCE_ALL_ACCOUNTS,
        CalendarExport.PREFERENCE_ALL_CALENDARS, PREFERENCE_DAYS, PimSyncCalendar.PREFERENCE_BIRTHDAYS)

    private fun prefs(context: Context) = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)

    /** Appelé après chaque synchro réussie ; n'interrompt jamais la synchronisation. */
    @Synchronized
    fun runIfDue(context: Context) {
        val preferences = prefs(context)
        val now = System.currentTimeMillis()
        if (!ContactExport.isDue(preferences.getInt(PREFERENCE_DAYS, 0), preferences.getLong(PREFERENCE_LAST_SUCCESS, 0L), now)) return
        // Après un échec, on ne réessaie pas à chaque synchro.
        val sinceLast = now - preferences.getLong(PREFERENCE_LAST_TIME, 0L)
        if (sinceLast in 0 until RETRY_MILLIS) return
        runCatching { runNow(context) }
    }

    /** Bloquant. Renvoie le compte-rendu, ou lève l'erreur après l'avoir notée. */
    @Synchronized
    fun runNow(context: Context): String = try {
        val name = write(context)
        prefs(context).edit().putLong(PREFERENCE_LAST_SUCCESS, System.currentTimeMillis()).apply()
        remember(context, "Sauvegarde réussie : $name" + if (hasPassword(context)) " (protégée par mot de passe)." else " (sans mot de passe).")
    } catch (error: Exception) {
        remember(context, "Sauvegarde impossible : ${error.message ?: error.javaClass.simpleName}")
        throw error
    }

    private fun write(context: Context): String {
        fun included(id: String) = BackupSources.isIncluded(context, id)
        val preferences = prefs(context)
        val folder = preferences.getString(PREFERENCE_TREE, null)?.let { DocumentFile.fromTreeUri(context, Uri.parse(it)) }
            ?: error("aucun dossier de sauvegarde choisi.")
        check(folder.canWrite()) { "le dossier de sauvegarde n’est pas accessible." }
        // Lu avant tout : si le mot de passe n'est plus lisible, on n'écrit surtout pas une archive en clair.
        val password = password(context)
        val device = DeviceIdentity.current(context, preferences)
        val now = System.currentTimeMillis()
        val contacts = included(BackupSources.CONTACTS)
        val calendars = included(BackupSources.CALENDARS)
        val files = if (contacts || calendars) store(context) else null
        val operations = files?.readAll()?.operations.orEmpty().filter { if (isCalendar(it.objectId)) calendars else contacts }
        val content = BackupContent(
            device = device,
            createdAtMillis = now,
            operations = operations,
            images = operations.filter { PimSyncObjects.isContact(it.objectId) }.flatMap { ContactBlob.referencesIn(it.payload.orEmpty()) }.distinct()
                .mapNotNull { reference -> files?.readBlob(reference)?.let { reference to it } }.toMap(),
            settings = if (!included(BackupSources.SETTINGS)) emptyMap() else preferences.all.filter { (name, value) -> value != null && (name in SETTINGS || name.startsWith(MODE_PREFIX)) }.mapValues { it.value!! },
            keys = if (!calendars) emptyMap() else preferences.all.filterKeys { it.startsWith(KEY_PREFIX) }.map { it.key.removePrefix(KEY_PREFIX) to it.value.toString() }.toMap(),
            contactsVcf = if (contacts && granted(context, Manifest.permission.READ_CONTACTS)) export { ContactExport.exportAll(context, it, all = false, images = false) } else null,
            calendarsIcs = if (calendars && PimSyncCalendar.hasPermissions(context)) export { CalendarExport.exportAll(context, it, all = false) } else null,
            others = BackupSources.others(context).filter { included(it.id) }.map { BackupOther(it.label, it.kind, it.count, it.read()) }
        )
        val prefix = "PIMSync-sauvegarde-$device-"
        val name = prefix + SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ROOT).format(Date(now)) + ".zip"
        val file = folder.createFile("application/zip", name) ?: error("création du fichier impossible.")
        try {
            context.contentResolver.openOutputStream(file.uri, "wt")?.use { BackupArchive.write(content, password, it) }
                ?: error("ouverture du fichier refusée.")
        } catch (error: Exception) {
            file.delete()
            throw error
        }
        // Seulement les archives de cet appareil jamais renommées, et seulement une fois la nouvelle écrite.
        val mine = Regex(Regex.escape(prefix) + "\\d{4}-\\d{2}-\\d{2}-\\d{6}\\.zip")
        folder.listFiles().mapNotNull { doc -> doc.name?.takeIf(mine::matches)?.let { it to doc } }
            .sortedByDescending { it.first }.drop(KEPT).forEach { runCatching { it.second.delete() } }
        return name
    }

    private fun export(write: (java.io.OutputStream) -> Unit): ByteArray = ByteArrayOutputStream().also(write).toByteArray()

    private fun granted(context: Context, permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun store(context: Context): SafOperationStore {
        val preferences = prefs(context)
        val root = preferences.getString("tree_uri", null)?.let { DocumentFile.fromTreeUri(context, Uri.parse(it)) }
            ?: error("choisis d’abord le dossier partagé PIMSync.")
        check(root.canRead() && root.canWrite()) { "le dossier partagé PIMSync n’est pas accessible." }
        return SafOperationStore(context, root, DeviceIdentity.current(context, preferences))
    }

    fun read(context: Context, uri: Uri, password: String?): BackupContent =
        context.contentResolver.openInputStream(uri)?.use { BackupArchive.read(it, password?.toCharArray()) } ?: error("fichier illisible.")

    fun isCalendar(objectId: String) = objectId.startsWith(CalendarDefs.PREFIX) || objectId.startsWith(PimSyncCalendar.EVENT_PREFIX)

    /** Ce que l'utilisateur a coché. [others] : comptes et agendas à copier dans PIMSync, donc sur tous ses appareils. */
    class Choice(val contacts: Boolean, val calendars: Boolean, val includeChanged: Boolean, val settings: Boolean, val others: List<BackupOther>)

    /** Bloquant. Renvoie le compte-rendu. */
    fun restore(context: Context, content: BackupContent, choice: Choice): String = JournalLock.write { restoreLocked(context, content, choice) }

    private fun restoreLocked(context: Context, content: BackupContent, choice: Choice): String {
        // Tous les contrôles avant la première écriture.
        val cards = choice.others.filter { it.kind == BackupOther.Kind.CONTACTS }.flatMap { ContactPayload.fromArchive(it.bytes.toString(Charsets.UTF_8)) }
        val events = choice.others.filter { it.kind == BackupOther.Kind.CALENDAR }.flatMap { ICalendarCodec.decode(it.bytes.toString(Charsets.UTF_8)) }
        if (cards.isNotEmpty()) check(ContactImport.ready(context)) { "active d’abord les contacts PIMSync (onglet Contact)." }
        if (events.isNotEmpty()) {
            check(PimSyncCalendar.ready(context)) { "active d’abord l’agenda PIMSync (onglet Agenda)." }
            PimSyncCalendar.importTarget(context)
        }
        val files = store(context)
        val engine = PimSyncEngine(SnapshotStore(files), DeviceIdentity.current(context, prefs(context)))
        val saved = BackupArchive.engineOf(content).inspectAll().filter { if (isCalendar(it.objectId)) choice.calendars else choice.contacts }
        val plan = BackupRestore.plan(engine.inspectAll(), saved, choice.includeChanged) { id ->
            listOfNotNull(CalendarSettings.key(context, id), content.keys[id]?.let { runCatching { CalendarCrypto.keyFromText(it) }.getOrNull() })
        }
        // Les images avant les fiches qui les citent.
        plan.writes.flatMap { ContactBlob.referencesIn(it.payload) }.distinct().mapNotNull(content.images::get).forEach(files::writeBlob)
        BackupRestore.apply(engine, plan)
        val keys = BackupRestore.usableKeys(engine.inspectAll(), if (choice.calendars) content.keys else emptyMap()) { CalendarSettings.key(context, it) != null }
        keys.forEach { (id, key) -> CalendarSettings.setKey(context, id, key) }
        if (choice.settings) restoreSettings(context, content.settings)
        val copiedContacts = copyContacts(context, engine, cards)
        val copiedEvents = if (events.isEmpty()) 0 else CalendarImport.addSeries(context, events, knownUids(context, engine)).first
        if (prefs(context).getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)) PimSyncSchedule.requestNow()
        PimSyncSchedule.requestCalendarNow(context)
        return buildString {
            fun count(prefix: String) = plan.writes.count { it.objectId.startsWith(prefix) }
            append("Restauré : ${plan.writes.count { PimSyncObjects.isContact(it.objectId) }} contact(s), ")
            append("${count(CalendarDefs.PREFIX)} agenda(s), ${count(PimSyncCalendar.EVENT_PREFIX)} événement(s).")
            if (keys.isNotEmpty()) append("\n${keys.size} agenda(s) privé(s) déverrouillé(s).")
            if (cards.isNotEmpty()) append("\nAutres comptes : $copiedContacts contact(s) copié(s) dans PIMSync, ${cards.size - copiedContacts} déjà présent(s) ou en double.")
            if (events.isNotEmpty()) append("\nAutres agendas : $copiedEvents événement(s) copié(s) dans PIMSync, ${events.size - copiedEvents} déjà présent(s).")
            if (choice.settings) append("\nRéglages repris.")
            if (plan.conflicts > 0) append("\n${plan.conflicts} élément(s) en conflit laissé(s) tels quels.")
            if (plan.locked > 0) append("\n${plan.locked} événement(s) ignoré(s) : il manque le mot de passe de leur agenda.")
        }
    }

    private fun payloads(engine: PimSyncEngine, wanted: (String) -> Boolean) =
        engine.inspectAll().filter { wanted(it.objectId) }.flatMap(CalendarProtection::payloads)

    private fun copyContacts(context: Context, engine: PimSyncEngine, cards: List<PimContactCard>): Int {
        if (cards.isEmpty()) return 0
        // Le journal, plus les fiches PIMSync de ce téléphone pas encore envoyées.
        val known = payloads(engine, PimSyncObjects::isContact).mapNotNull { runCatching { VCardCodec.decode(it) }.getOrNull() } +
            VCardFileImport.parse(export { ContactExport.exportAll(context, it, all = false) }.toString(Charsets.UTF_8))
        val adapter = PimSyncContactsSyncAdapter(context.applicationContext)
        return BackupRestore.newContacts(known, cards).onEach { adapter.insertLocalContact(it) }.size
    }

    /** Événements restaurés à l'instant au journal, pas encore affichés dans l'agenda du téléphone. */
    private fun knownUids(context: Context, engine: PimSyncEngine): Set<String> = payloads(engine) { it.startsWith(PimSyncCalendar.EVENT_PREFIX) }
        .mapNotNull { payload -> runCatching { EventPayload.unwrap(payload) { CalendarSettings.key(context, it) } }.getOrNull()?.master?.uid }
        .filter { it.isNotBlank() }.toSet()

    private fun restoreSettings(context: Context, settings: Map<String, Any>) {
        prefs(context).edit().apply {
            settings.forEach { (name, value) ->
                when {
                    name == PimSyncSchedule.PREFERENCE_PERIOD_MINUTES ->
                        (value as? Int)?.takeIf { v -> PimSyncSchedule.CHOICES.any { it.second == v } }?.let { putInt(name, it) }
                    name == PREFERENCE_DAYS -> (value as? Int)?.takeIf { it in 0..366 }?.let { putInt(name, it) }
                    name == PimSyncCalendar.PREFERENCE_BIRTHDAYS ->
                        (value as? Boolean)?.let { putBoolean(name, it && granted(context, Manifest.permission.READ_CONTACTS)) }
                    name in SETTINGS -> (value as? Boolean)?.let { putBoolean(name, it) }
                    name.startsWith(MODE_PREFIX) -> CalendarMode.values().firstOrNull { it.name == value }?.let { putString(name, it.name) }
                }
            }
        }.commit()
        PimSyncSchedule.applyPeriod(context)
    }

    private fun remember(context: Context, message: String): String {
        prefs(context).edit().putLong(PREFERENCE_LAST_TIME, System.currentTimeMillis()).putString(PREFERENCE_LAST_RESULT, message).apply()
        return message
    }

    // --- Mot de passe : gardé pour sauvegarder sans demander, scellé par une clé du téléphone qui n'en sort pas. ---

    fun hasPassword(context: Context) = prefs(context).contains(PREFERENCE_PASSWORD)

    fun setPassword(context: Context, password: String?) {
        if (password == null) { prefs(context).edit().remove(PREFERENCE_PASSWORD).apply(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, sealingKey(create = true)) }
        val sealed = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        prefs(context).edit().putString(PREFERENCE_PASSWORD,
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    private fun password(context: Context): CharArray? {
        val text = prefs(context).getString(PREFERENCE_PASSWORD, null) ?: return null
        return try {
            val (iv, sealed) = text.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, sealingKey(create = false), GCMParameterSpec(128, iv))
                String(doFinal(sealed), Charsets.UTF_8).toCharArray()
            }
        } catch (error: Exception) {
            throw IllegalStateException("le mot de passe de sauvegarde est à saisir à nouveau dans Réglages.", error)
        }
    }

    private fun sealingKey(create: Boolean): SecretKey {
        val alias = "pimsync-backup"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "clé absente" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
}
