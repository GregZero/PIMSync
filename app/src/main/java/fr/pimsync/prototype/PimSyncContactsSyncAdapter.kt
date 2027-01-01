package fr.pimsync.prototype

import android.accounts.Account
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.Context
import android.content.ContentUris
import android.content.ContentValues
import android.content.OperationApplicationException
import android.content.SyncResult
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.engine.ConflictHeads
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.Operation
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.SnapshotStore
import fr.pimsync.engine.VersionVector
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** [target] : compte dont ce synchroniseur écrit les fiches ; les fiches des proches sont dans un compte à part. */
class PimSyncContactsSyncAdapter(
    private val context: Context, private val target: Account = PimSyncAccount.account()
) : AbstractThreadedSyncAdapter(context, true, false) {
    override fun onPerformSync(
        account: Account,
        extras: Bundle,
        authority: String,
        provider: ContentProviderClient,
        syncResult: SyncResult
    ) = Busy.sync(authority, "Synchronisation des contacts…") {
            // Une fiche modifiée dans le compte Commun lance la même synchro, qui s'occupe des deux.
            JournalLock.write {
                synchronize(target, syncResult)
                // Pas pendant la synchro de l'ancien compte Commun lui-même : Android l'interromprait.
                if (account == PimSyncAccount.account()) CommonFolder.dropLegacyAccount(context)
            }
            if (account == target) PimSyncSchedule.noteRun(context, authority, extras)
        }

    private fun synchronize(account: Account, syncResult: SyncResult) {
        try {
            check(context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(android.Manifest.permission.WRITE_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                "Les autorisations Contacts sont nécessaires pour synchroniser le compte PIMSync."
            }
            val preferences = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)
            val treeUri = preferences.getString("tree_uri", null)?.let(Uri::parse)
                ?: throw IOException("Choisissez d’abord le dossier PIMSync partagé dans l’application.")
            val root = DocumentFile.fromTreeUri(context, treeUri)?.takeIf { it.canRead() && it.canWrite() }
                ?: throw IOException("Le dossier PIMSync partagé n’est pas accessible.")
            val deviceId = DeviceIdentity.current(context, preferences)
            // Le journal est lu une seule fois : ce que Syncthing dépose pendant la synchro sera vu à la suivante.
            val files = SafOperationStore(context, root, deviceId)
            val store = SnapshotStore(files)
            val journalRead = store.readAll()
            check(journalRead.invalidRecords.isEmpty()) {
                "Le journal contient un fichier incomplet ou écrit par une version plus récente de PIMSync. " +
                    "Attendez la fin de Syncthing ou mettez l’application à jour, puis relancez la synchronisation."
            }
            val engine = PimSyncEngine(store, deviceId)
            val label = readSharedLabel(account)
            applySharedLabel(account, engine, label)
            uploadAndroidChanges(account, engine, files)
            // Une fiche créée avec le libellé n'a son identifiant qu'une fois envoyée.
            applySharedLabel(account, engine, label)
            downloadPimSyncContacts(account, engine, deviceId, files)
            completeOlderContacts(account, engine, files)
            ensureUngroupedContactsVisible(account)
            // Un souci dans Commun n'empêche jamais la synchro de Personnel, déjà faite.
            if (CommonFolder.syncContacts(context, engine, files)) downloadPimSyncContacts(account, engine, deviceId, files)
            val allInspections = engine.inspectAll()
            // Simple repère à l'écran : un refus d'Android ne fait pas échouer la synchro.
            runCatching { showSharedLabel(account, allInspections, label) }.onFailure { Log.w(TAG, "Libellé des contacts partagés impossible", it) }
            val inspections = allInspections.filter { PimSyncObjects.isContact(it.objectId) }
            val journalCount = inspections.count { it.state is ObjectState.Current }
            val conflictCount = inspections.count { it.state is ObjectState.Conflict }
            val contactCount = countAccountContacts(account)
            val conflictNotice = if (conflictCount > 0) {
                " ATTENTION : $conflictCount conflit(s) de contact à résoudre (bandeau « conflits à régler » de l’onglet Contact)."
            } else {
                ""
            }
            ConflictNotifier.update(context, preferences, PimSyncObjects.conflictIds(allInspections))
            val quarantineNotice = if (journalRead.quarantinedRecords.isNotEmpty()) {
                " ${journalRead.quarantinedRecords.size} fichier(s) corrompu(s) du journal ignoré(s) : " +
                    journalRead.quarantinedRecords.take(3).joinToString(", ") + "."
            } else {
                ""
            }
            context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).edit()
                .putInt(PimSyncAccount.PREFERENCE_CONTACT_COUNT, contactCount)
                .putInt(PimSyncAccount.PREFERENCE_CONFLICT_COUNT, conflictCount)
                .putBoolean(PimSyncAccount.PREFERENCE_LAST_SYNC_OK, true)
                .apply()
            Backup.runIfDue(context)
            saveSyncResult(
                "Réussite — journal : $journalCount contact(s) ; Contacts Android : " +
                    "$contactCount fiche(s) dans le compte PIMSync.$conflictNotice$quarantineNotice"
            )
        } catch (error: Exception) {
            Log.e(TAG, "Synchronisation du compte Contacts PIMSync impossible", error)
            context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).edit()
                .putBoolean(PimSyncAccount.PREFERENCE_LAST_SYNC_OK, false).apply()
            saveSyncResult("Échec — ${error.message ?: error.javaClass.simpleName}")
            syncResult.stats.numIoExceptions++
        }
    }

    private fun countAccountContacts(account: Account): Int {
        var total = 0
        context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts.DELETED),
            "${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND ${ContactsContract.RawContacts.ACCOUNT_TYPE} = ?",
            arrayOf(account.name, account.type),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getInt(0) == 0) total++
            }
        }
        return total
    }

    private fun saveSyncResult(result: String) {
        context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE).edit()
            .putString(PimSyncAccount.PREFERENCE_LAST_CONTACTS_SYNC_RESULT, result)
            .putLong(PimSyncAccount.PREFERENCE_LAST_CONTACTS_SYNC_TIME, System.currentTimeMillis())
            .commit()
    }

    private fun uploadAndroidChanges(account: Account, engine: PimSyncEngine, files: SafOperationStore) {
        val rows = readRows(account, "${ContactsContract.RawContacts.DIRTY} = 1")
        if (rows.isEmpty()) return
        val journal = engine.inspectAll().associateBy { it.objectId }
        for (row in rows) {
            val ownId = row.sourceId?.takeIf(PimSyncObjects::isContact)
            val base = decodeVersion(row.syncVersion)
            if (row.deleted) {
                if (ownId != null) engine.deleteFromBase(ownId, base)
                context.contentResolver.delete(
                    syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI), "${ContactsContract.RawContacts._ID} = ?", arrayOf(row.id.toString())
                )
                continue
            }
            val objectId = ownId ?: "${PimSyncObjects.CONTACT_PREFIX}${UUID.randomUUID()}"
            val history = journal[objectId]?.history.orEmpty()
            val known = journal[objectId]?.at(base)?.takeIf { it.payload != null }
            val knownCard = known?.let { ContactPayload.read(it, history) }
            val read = readCard(row.id, row.photoPrint, knownCard)
            val local = read.card
            var card = local
            if (known != null && knownCard != null) {
                // Une version antérieure a pu oublier des champs ici : ils ne comptent pas comme supprimés.
                card = if (row.level < VCardCodec.FORMAT) ContactPayload.repairLocal(local, known, knownCard, row.level)
                    else ContactPayload.withClearedFlags(local, knownCard)
                // Image pas encore arrivée par Syncthing : l'utilisateur n'a pas pu la retirer.
                if (row.waiting) card = card.copy(extras = card.extras + missingImages(card, knownCard))
            }
            val mark = if (row.waiting) WAITING else MARK
            if (knownCard != null && ContactPayload.same(card, knownCard)) {
                // Android a signalé la fiche, mais rien de partagé n'a changé (sonnerie…) : pas de nouvelle version,
                // qui pourrait créer un conflit pour rien. Une fiche d'une ancienne version sera complétée plus loin.
                markSynced(row, objectId, base, if (row.level < VCardCodec.FORMAT) row.mark else mark + photoPrint(row.id))
                continue
            }
            read.blobs.values.forEach(files::writeBlob)
            val operation = engine.upsertFromBase(objectId, VCardCodec.encode(card), base)
            // Si la fiche vient d'être modifiée à nouveau, elle reste à envoyer et la correction attendra la synchro suivante.
            if (ContactPayload.asShown(card) == ContactPayload.asShown(local) ||
                !replaceRawContact(account, row, objectId, card, operation.version, read.blobsOr(files))) {
                markSynced(row, objectId, operation.version, mark + photoPrint(row.id))
            }
        }
    }

    /** Lignes de [known] dont l'image n'est pas sur ce téléphone. */
    private fun missingImages(card: PimContactCard, known: PimContactCard): List<PimExtraRow> {
        val present = card.extras.map { it.blob }.toSet()
        return known.extras.filter { ContactBlob.isReference(it.blob) && it.blob !in present }
    }

    /** Note la version envoyée. La fiche ne redevient « propre » que si personne ne l'a modifiée depuis sa lecture. */
    private fun markSynced(row: RawContactRow, objectId: String, version: VersionVector, mark: String?) {
        val uri = syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI)
        val values = ContentValues().apply {
            put(ContactsContract.RawContacts.SOURCE_ID, objectId)
            put(ContactsContract.RawContacts.SYNC1, encodeVersion(version))
            put(ContactsContract.RawContacts.SYNC2, mark)
        }
        val clean = ContentValues(values).apply { put(ContactsContract.RawContacts.DIRTY, 0) }
        val updated = context.contentResolver.update(
            uri, clean, "${ContactsContract.RawContacts._ID} = ? AND ${ContactsContract.RawContacts.VERSION} = ?",
            arrayOf(row.id.toString(), row.localVersion.toString())
        )
        if (updated == 0) context.contentResolver.update(uri, values, "${ContactsContract.RawContacts._ID} = ?", arrayOf(row.id.toString()))
    }

    private fun downloadPimSyncContacts(account: Account, engine: PimSyncEngine, ownDeviceId: String, files: SafOperationStore) {
        val local = readRows(account, "${ContactsContract.RawContacts.SOURCE_ID} IS NOT NULL").groupBy { it.sourceId }
        for (inspection in engine.inspectAll().filter { PimSyncObjects.isContact(it.objectId) }) {
            val existing = local[inspection.objectId]?.first()
            when (val state = inspection.state) {
                is ObjectState.Current -> {
                    if (existing?.dirty == true) continue
                    if (existing == null || decodeVersion(existing.syncVersion) != state.operation.version) {
                        val received = ContactPayload.read(state.operation, inspection.history)
                        // Ce que ce téléphone a de plus, qu'une ancienne version n'a pas su envoyer, est gardé, et
                        // completeOlderContacts le partagera.
                        val read = existing?.let { readCard(it.id) }
                        val card = if (read == null) received
                            else ContactPayload.fillFlags(ContactPayload.complete(received, read.card, existing.level), read.card)
                        val incomplete = existing != null && ContactPayload.hasMore(card, received, existing.level)
                        replaceRawContact(account, existing, inspection.objectId, card, state.operation.version, read.blobsOr(files),
                            level = if (incomplete) existing!!.level else VCardCodec.FORMAT)
                    }
                }
                is ObjectState.Deleted -> if (existing != null && !existing.dirty) {
                    context.contentResolver.delete(
                        syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI),
                        "${ContactsContract.RawContacts._ID} = ? AND ${ContactsContract.RawContacts.VERSION} = ?",
                        arrayOf(existing.id.toString(), existing.localVersion.toString())
                    )
                }
                is ObjectState.Conflict -> if (existing == null) {
                    // Keep the contact visible while the conflict is open: show one of the competing versions.
                    // Every version stays in the journal, so nothing is decided until the user resolves it.
                    ConflictHeads.preferredForDisplay(state.concurrentOperations, ownDeviceId)?.let { shown ->
                        replaceRawContact(account, null, inspection.objectId, ContactPayload.read(shown, inspection.history), shown.version,
                            files::readBlob)
                    }
                }
                ObjectState.Missing -> Unit
            }
        }
    }

    /**
     * Une seule fois par fiche, après une mise à jour de PIMSync : corrige ici ce que l'ancienne version a mal rangé et
     * envoie au journal ce que seul ce téléphone possède. Les autres fiches ne sont pas réécrites, pour que deux
     * téléphones mis à jour en même temps ne créent pas de conflits. Ajoute aussi les images arrivées après leur fiche.
     */
    private fun completeOlderContacts(account: Account, engine: PimSyncEngine, files: SafOperationStore) {
        val rows = readRows(account, "(${ContactsContract.RawContacts.SYNC2} IS NULL OR ${ContactsContract.RawContacts.SYNC2} NOT LIKE '$MARK%') AND " +
            "${ContactsContract.RawContacts.DIRTY} = 0 AND ${ContactsContract.RawContacts.DELETED} = 0 AND ${ContactsContract.RawContacts.SOURCE_ID} IS NOT NULL")
        if (rows.isEmpty()) return
        val journal: Map<String, ObjectInspection> = engine.inspectAll().associateBy { it.objectId }
        for (row in rows) {
            val inspection = journal[row.sourceId] ?: continue
            val operation = (inspection.state as? ObjectState.Current)?.operation ?: continue
            if (!PimSyncObjects.isContact(inspection.objectId) || decodeVersion(row.syncVersion) != operation.version) continue
            val shared = ContactPayload.read(operation, inspection.history)
            val read = readCard(row.id, row.photoPrint, shared)
            val local = read.card
            if (row.waiting) {
                val missing = missingImages(local, shared)
                if (missing.none { files.readBlob(it.blob) != null }) continue
                replaceRawContact(account, row, inspection.objectId, local.copy(extras = local.extras + missing), operation.version, read.blobsOr(files))
                continue
            }
            val card = ContactPayload.repairLocal(local, operation, shared, row.level)
            val version = if (ContactPayload.hasMore(card, shared, row.level)) {
                read.blobs.values.forEach(files::writeBlob)
                engine.upsertFromBase(inspection.objectId, VCardCodec.encode(card), operation.version).version
            } else {
                operation.version
            }
            if (ContactPayload.asShown(card) == ContactPayload.asShown(local) ||
                !replaceRawContact(account, row, inspection.objectId, card, version, read.blobsOr(files))) {
                markSynced(row, inspection.objectId, version, MARK + photoPrint(row.id))
            }
        }
    }

    // --- Fiches partagées par les proches, dans le compte Commun ([target]) ---

    /** Fiche reçue à afficher. [key] : clé de modification, si le mot de passe a été saisi sur ce téléphone. */
    class Received(val operation: Operation, val from: String, val key: SharedKeys.Pair?, val readOnly: Boolean) {
        /** Libellé de la fiche dans l'appli Contacts : il dit si une modification sera gardée. */
        val label get() = "Partagé par $from · " + if (key != null) "modifiable" else "lecture seule"
    }

    /**
     * Envoie dans Commun les fiches reçues que l'utilisateur a modifiées, s'il en a le droit ; sinon la fiche d'origine
     * reviendra. [adopt] : fiche que l'utilisateur a créée directement dans ce compte. Renvoie ce qui n'est pas gardé.
     */
    fun uploadReceived(journal: SharedJournal, engine: PimSyncEngine, received: Map<String, Received>, adopt: (ReadContact) -> Unit): List<LostEdit> {
        val lost = mutableListOf<LostEdit>()
        for (row in readRows(target, "${ContactsContract.RawContacts.DIRTY} = 1")) {
            val sharedId = row.sourceId
            if (sharedId == null && !row.deleted) adopt(readCard(row.id))
            val item = received[sharedId]
            if (sharedId != null && item != null) {
                val key = item.key
                val base = decodeVersion(row.syncVersion)
                val known = journal.history(sharedId).firstOrNull { it.version == base && it.payload != null }
                val before = VCardCodec.decode((known ?: item.operation).payload.orEmpty())
                fun lose(reason: LostEdit.Reason) { lost += LostEdit(sharedId, before.displayName.ifBlank { "Sans nom" }, item.from, reason) }
                // Android signale aussi une fiche dont rien de partagé n'a changé (favori, libellé, sonnerie) : rien à dire.
                val local = if (row.deleted) null else SharedContact.project(readCard(row.id, row.photoPrint, before).card, notes = true)
                if (local == null) lose(LostEdit.Reason.DELETED)
                else if (key == null || known == null) {
                    if (!ContactPayload.same(local, before)) lose(if (item.readOnly) LostEdit.Reason.READ_ONLY else if (key == null) LostEdit.Reason.PASSWORD else LostEdit.Reason.OTHER)
                } else {
                    val withNote = before.notes.isNotEmpty()
                    if (!withNote && local.notes.any(String::isNotBlank)) lose(LostEdit.Reason.NOTE)
                    val card = SharedContact.project(local, notes = withNote)
                    val version = if (ContactPayload.same(card, before)) base
                        else journal.signing(key) { engine.upsertFromBase(sharedId, VCardCodec.encode(card), base) }.version
                    markSynced(row, sharedId, version, MARK + photoPrint(row.id))
                    // Le libellé a pu être retiré avec cette modification : [showReceived] remettra la fiche en accord.
                    setLabel("${ContactsContract.RawContacts._ID} = ?", arrayOf(row.id.toString()), null)
                    continue
                }
            }
            context.contentResolver.delete(syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI), "${ContactsContract.RawContacts._ID} = ?", arrayOf(row.id.toString()))
        }
        return lost
    }

    private fun setLabel(selection: String, args: Array<String>, label: String?) = context.contentResolver.update(
        syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI), ContentValues().apply { put(ContactsContract.RawContacts.SYNC3, label) }, selection, args)

    fun showReceived(received: Map<String, Received>) {
        val rows = readRows(target, "${ContactsContract.RawContacts.SOURCE_ID} IS NOT NULL").groupBy { it.sourceId }
        for ((sharedId, item) in received) {
            val existing = rows[sharedId]?.first()
            if (existing?.dirty == true) continue
            if (existing == null || decodeVersion(existing.syncVersion) != item.operation.version || existing.label != item.label) {
                val card = VCardCodec.decode(item.operation.payload.orEmpty()).copy(categories = listOf(item.label))
                if (replaceRawContact(target, existing, sharedId, card, item.operation.version, { null })) setLabel(
                    "${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND ${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.SOURCE_ID} = ?",
                    arrayOf(target.name, target.type, sharedId), item.label)
            }
        }
        dropOldLabels(received.values.map { it.label }.toSet())
        for (row in rows.values.flatten()) if (row.sourceId !in received && !row.dirty) context.contentResolver.delete(
            syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI),
            "${ContactsContract.RawContacts._ID} = ? AND ${ContactsContract.RawContacts.VERSION} = ?", arrayOf(row.id.toString(), row.localVersion.toString())
        )
        // Indication pour l'appli Contacts, que certaines ignorent : la synchro annule de toute façon ce qui n'est pas permis.
        for ((editable, group) in received.entries.groupBy { it.value.key != null }) group.chunked(200).forEach { some ->
            runCatching {
                context.contentResolver.update(syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI),
                    ContentValues().apply { put(ContactsContract.RawContacts.RAW_CONTACT_IS_READ_ONLY, if (editable) 0 else 1) },
                    "${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND ${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND " +
                        "${ContactsContract.RawContacts.RAW_CONTACT_IS_READ_ONLY} != ${if (editable) 0 else 1} AND " +
                        "${ContactsContract.RawContacts.SOURCE_ID} IN (${some.joinToString(",") { "?" }})",
                    arrayOf(target.name, target.type) + some.map { it.key })
            }
        }
        ensureUngroupedContactsVisible(target)
    }

    /** Libellés « Partagé par… » qui ne servent plus : mot de passe saisi, nom changé, partage arrêté. */
    private fun dropOldLabels(wanted: Set<String>) {
        val groups = syncAdapterUri(ContactsContract.Groups.CONTENT_URI)
        context.contentResolver.query(groups, arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE),
            "${ContactsContract.Groups.ACCOUNT_NAME} = ? AND ${ContactsContract.Groups.ACCOUNT_TYPE} = ?", arrayOf(target.name, target.type), null
        )?.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0) to c.getString(1).orEmpty()) } }.orEmpty()
            .filter { (id, title) -> title.startsWith("Partagé par ") && title !in wanted && labelRows(id).isEmpty() }
            .forEach { (id) -> context.contentResolver.delete(groups, "${ContactsContract.Groups._ID} = ?", arrayOf(id.toString())) }
    }

    /**
     * Ajoute une fiche au compte PIMSync comme si l'utilisateur l'avait créée dans Contacts :
     * elle reste « sale » et le prochain sync l'inscrit au journal (import d'un autre compte ou d'un .vcf).
     * [phoneOnly] : réglages propres à ce téléphone, repris de l'original. Renvoie l'identifiant de la fiche créée.
     */
    fun insertLocalContact(card: PimContactCard, phoneOnly: PhoneOnly = PhoneOnly()): Long {
        var created = 0L
        replaceRawContact(PimSyncAccount.account(), null, null, card.copy(photo = ContactPhoto.normalize(card.photo)), null, { null },
            phoneOnly = phoneOnly) { created = it }
        return created
    }

    /** Lit une fiche de n'importe quel compte (Google, SIM, téléphone…) pour l'importer dans PIMSync. */
    fun readCardForImport(rawContactId: Long): PimContactCard = readCard(rawContactId, inlineBlobs = true).card

    /** Comme [readCardForImport], avec ce qui ne peut pas être copié et les réglages propres à ce téléphone. */
    fun readForMove(rawContactId: Long): ReadContact = readCard(rawContactId, inlineBlobs = true)

    /** Réglages d'une fiche qui n'ont de sens que sur ce téléphone : gardés par un déplacement, jamais synchronisés. */
    data class PhoneOnly(
        val ringtone: String? = null,
        val pinned: Int = 0,
        /** Carte SIM préférée d'un numéro : numéro → colonnes d'Android. */
        val sims: Map<String, Pair<String, String?>> = emptyMap()
    )

    /** [blobs] : contenu des références de la fiche. [leftBehind] : lignes illisibles ou propres à ce téléphone, par leur identifiant. */
    class ReadContact(val card: PimContactCard, val blobs: Map<String, ByteArray>, val leftBehind: Map<Long, String>, val phoneOnly: PhoneOnly)

    private fun ReadContact?.blobsOr(files: SafOperationStore): (String) -> ByteArray? = { this?.blobs?.get(it) ?: files.readBlob(it) }

    /**
     * [objectId] et [version] nuls : nouvelle fiche locale, que le prochain sync enverra au journal.
     * [level] : format jusqu'auquel la fiche est à jour ; en dessous du format actuel, [completeOlderContacts] la reprendra.
     * [blob] : contenu d'une référence `sha256:…`, nul s'il n'est pas encore arrivé.
     * Renvoie faux, sans rien écrire, si la fiche a été modifiée depuis la lecture de [existing].
     */
    private fun replaceRawContact(
        account: Account,
        existing: RawContactRow?,
        objectId: String?,
        card: PimContactCard,
        version: VersionVector?,
        blob: (String) -> ByteArray?,
        level: Int = VCardCodec.FORMAT,
        phoneOnly: PhoneOnly = PhoneOnly(),
        written: (Long) -> Unit = {}
    ): Boolean {
        val rawContactId = existing?.id
        val before = rawContactId?.let(::readUnportable)
        val sims = if (rawContactId == null) phoneOnly.sims else readSims(rawContactId)
        val operations = arrayListOf<ContentProviderOperation>()
        val rawUri = syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI)
        val dataUri = syncAdapterUri(ContactsContract.Data.CONTENT_URI)
        val rawIndex = if (rawContactId == null) {
            val insert = ContentProviderOperation.newInsert(rawUri)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, account.name)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, account.type)
                .withValues(ContentValues().apply {
                    putOptions(card)
                    phoneOnly.ringtone?.let { put(ContactsContract.RawContacts.CUSTOM_RINGTONE, it) }
                    if (phoneOnly.pinned > 0) put(ContactsContract.RawContacts.PINNED, phoneOnly.pinned)
                })
            operations += if (objectId != null && version != null) {
                insert.withValue(ContactsContract.RawContacts.SOURCE_ID, objectId)
                    .withValue(ContactsContract.RawContacts.SYNC1, encodeVersion(version))
                    .withValue(ContactsContract.RawContacts.DIRTY, 0)
                    .build()
            } else {
                insert.withValue(ContactsContract.RawContacts.DIRTY, 1).build()
            }
            0
        } else {
            checkNotNull(objectId); checkNotNull(version)
            operations += ContentProviderOperation.newAssertQuery(rawUri)
                .withSelection("${ContactsContract.RawContacts._ID} = ? AND ${ContactsContract.RawContacts.VERSION} = ?",
                    arrayOf(rawContactId.toString(), existing.localVersion.toString()))
                .withExpectedCount(1)
                .build()
            // Une ligne que PIMSync ne peut pas synchroniser reste en place, sauf si la version reçue apporte la sienne.
            val kept = before.orEmpty().filterValues { type -> card.extras.none { it.mimeType == type } }.keys
            operations += ContentProviderOperation.newDelete(dataUri)
                .withSelection("${ContactsContract.Data.RAW_CONTACT_ID} = ?" + kept.joinToString("") { " AND ${ContactsContract.Data._ID} != $it" },
                    arrayOf(rawContactId.toString()))
                .build()
            operations += ContentProviderOperation.newUpdate(rawUri)
                .withSelection("${ContactsContract.RawContacts._ID} = ?", arrayOf(rawContactId.toString()))
                .withValue(ContactsContract.RawContacts.SOURCE_ID, objectId)
                .withValue(ContactsContract.RawContacts.SYNC1, encodeVersion(version))
                .withValue(ContactsContract.RawContacts.SYNC2, if (level >= 2) "2:" else null)
                // Le libellé part avec les lignes : sans cette remise à zéro, on croirait que l'utilisateur l'a retiré.
                .withValue(ContactsContract.RawContacts.SYNC3, null)
                .withValue(ContactsContract.RawContacts.DIRTY, 0)
                .withValues(ContentValues().apply { putOptions(card) })
                .build()
            -1
        }

        // Android refuse un envoi groupé de plus d'environ 1 Mo : les grosses images partent une par une, après le reste.
        val large = mutableListOf<ContentProviderOperation.Builder>()
        var waiting = false

        fun addData(
            mimeType: String,
            value: String,
            type: Int? = null,
            label: String? = null,
            extraValues: Map<String, String> = emptyMap(),
            photo: ByteArray? = null,
            primary: Int = 0,
            apart: Boolean = false
        ) {
            val builder = ContentProviderOperation.newInsert(dataUri)
                .withValue(ContactsContract.Data.MIMETYPE, mimeType)
            if (type != null) builder.withValue(ContactsContract.Data.DATA2, type)
            if (label != null) builder.withValue(ContactsContract.Data.DATA3, label)
            extraValues.forEach { (column, fieldValue) -> builder.withValue(column, fieldValue) }
            if (value.isNotEmpty()) builder.withValue(ContactsContract.Data.DATA1, value)
            if (photo != null) builder.withValue(ContactsContract.Data.DATA15, photo)
            if (primary > 0) builder.withValue(ContactsContract.Data.IS_PRIMARY, 1)
            if (primary > 1) builder.withValue(ContactsContract.Data.IS_SUPER_PRIMARY, 1)
            if (apart) {
                large += builder
                return
            }
            if (rawContactId == null) {
                builder.withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawIndex)
            }
            else builder.withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
            operations += builder.build()
        }

        if (card.displayName.isNotBlank()) {
            val name = card.name
            addData(
                ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                card.displayName,
                extraValues = mapOf(
                    ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME to name.given,
                    ContactsContract.CommonDataKinds.StructuredName.MIDDLE_NAME to name.additional,
                    ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME to name.family,
                    ContactsContract.CommonDataKinds.StructuredName.PREFIX to name.prefix,
                    ContactsContract.CommonDataKinds.StructuredName.SUFFIX to name.suffix,
                    ContactsContract.CommonDataKinds.StructuredName.PHONETIC_GIVEN_NAME to name.phoneticGiven,
                    ContactsContract.CommonDataKinds.StructuredName.PHONETIC_MIDDLE_NAME to name.phoneticMiddle,
                    ContactsContract.CommonDataKinds.StructuredName.PHONETIC_FAMILY_NAME to name.phoneticFamily
                )
            )
        }
        val phones = card.typedPhones.ifEmpty { card.phones.map { PimLabeledValue(it) } }
        phones.forEach { addData(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, it.value, it.androidType ?: contactType(it.type, "phone"), it.label.takeIf(String::isNotBlank),
            sims[it.value]?.let { (component, id) -> listOfNotNull(SIM_COLUMNS[0] to component, id?.let { SIM_COLUMNS[1] to it }).toMap() }.orEmpty(), primary = it.primary ?: 0) }
        val emails = card.typedEmails.ifEmpty { card.emails.map { PimLabeledValue(it) } }
        emails.forEach { addData(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, it.value, it.androidType ?: contactType(it.type, "email"), it.label.takeIf(String::isNotBlank),
            if (it.displayName.isBlank()) emptyMap() else mapOf(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME to it.displayName), primary = it.primary ?: 0) }
        card.addresses.forEach { address ->
            addData(
                ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
                address.formatted,
                contactType(address.type, "postal"), address.label.takeIf(String::isNotBlank),
                mapOf(
                    ContactsContract.CommonDataKinds.StructuredPostal.POBOX to address.poBox,
                    ContactsContract.CommonDataKinds.StructuredPostal.NEIGHBORHOOD to address.extended,
                    ContactsContract.CommonDataKinds.StructuredPostal.STREET to address.street,
                    ContactsContract.CommonDataKinds.StructuredPostal.CITY to address.city,
                    ContactsContract.CommonDataKinds.StructuredPostal.REGION to address.region,
                    ContactsContract.CommonDataKinds.StructuredPostal.POSTCODE to address.postcode,
                    ContactsContract.CommonDataKinds.StructuredPostal.COUNTRY to address.country
                )
            )
        }
        if (card.organization.isNotBlank() || card.jobTitle.isNotBlank() || card.department.isNotBlank() || card.organizationDetails.isNotEmpty()) {
            addData(
                ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                card.organization,
                card.organizationDetails[2]?.toIntOrNull() ?: ContactsContract.CommonDataKinds.Organization.TYPE_WORK,
                extraValues = mapOf(
                    ContactsContract.CommonDataKinds.Organization.TITLE to card.jobTitle,
                    ContactsContract.CommonDataKinds.Organization.DEPARTMENT to card.department
                ) + card.organizationDetails.filterKeys { it in 3..VCardCodec.EXTRA_COLUMNS && it != 4 && it != 5 }.mapKeys { "data${it.key}" }
            )
        }
        card.birthday.takeIf(String::isNotBlank)?.let {
            addData(ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE, it, ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY)
        }
        card.notes.filter(String::isNotBlank).joinToString("\n")
            .takeIf(String::isNotBlank)
            ?.let { addData(ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE, it) }
        card.websites.forEach {
            addData(ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE, it.value, it.androidType, it.label.takeIf(String::isNotBlank))
        }
        card.categories.distinct().filter(String::isNotBlank).forEach { category ->
            val groupId = ensureCategoryGroup(account, category)
            addData(ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE, groupId.toString())
        }
        card.extras.filter { VCardCodec.isExtraType(it.mimeType) && VCardCodec.isPortable(it) }.forEach { extra ->
            val bytes = when {
                extra.blob.isEmpty() -> null
                ContactBlob.isReference(extra.blob) -> blob(extra.blob)
                else -> ContactBlob.fromInline(extra.blob)
            }
            if (extra.blob.isNotEmpty() && bytes == null) {
                // Syncthing n'a pas encore apporté l'image : une ligne vide ferait croire que le contact n'en a pas.
                waiting = true
                return@forEach
            }
            addData(extra.mimeType, "", extraValues = extra.columns.filterKeys { it in 1..VCardCodec.EXTRA_COLUMNS }.mapKeys { "data${it.key}" },
                photo = bytes, primary = extra.primary, apart = bytes != null && bytes.size > 100_000)
        }
        ContactPhoto.decode(card.photo)?.let { addData(ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE, "", photo = it) }
        val results = try {
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
        } catch (error: OperationApplicationException) {
            if (existing == null) throw error
            Log.i(TAG, "Fiche ${existing.id} modifiée pendant la synchro : reprise à la suivante")
            return false
        }
        val id = rawContactId ?: ContentUris.parseId(checkNotNull(results[0].uri))
        for (row in large) {
            try {
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, arrayListOf(row.withValue(ContactsContract.Data.RAW_CONTACT_ID, id).build()))
            } catch (error: Exception) {
                Log.w(TAG, "Image de la fiche $id non écrite", error)
                waiting = true
            }
        }
        if (objectId != null) {
            // Android vient de recalculer la vignette : son empreinte dira plus tard si la photo a été changée ici.
            val mark = when {
                level < 2 -> null
                level < VCardCodec.FORMAT -> "$level:"
                waiting -> WAITING
                else -> MARK
            }
            if (mark != null) context.contentResolver.update(rawUri, ContentValues().apply { put(ContactsContract.RawContacts.SYNC2, mark + photoPrint(id)) },
                "${ContactsContract.RawContacts._ID} = ?", arrayOf(id.toString()))
        } else if (large.isNotEmpty()) {
            // Une synchro a pu passer entre la fiche et son image : elle doit la relire.
            context.contentResolver.update(rawUri, ContentValues().apply { put(ContactsContract.RawContacts.DIRTY, 1) },
                "${ContactsContract.RawContacts._ID} = ?", arrayOf(id.toString()))
        }
        written(id)
        return true
    }

    private fun thumbnail(rawContactId: Long): ByteArray? = context.contentResolver.query(
        ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Photo.PHOTO),
        "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
        arrayOf(rawContactId.toString(), ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE), null
    )?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getBlob(0) else null }

    /** Empreinte de la photo telle qu'Android l'a rangée ; suit [MARK] ou [WAITING] dans SYNC2. */
    private fun photoPrint(rawContactId: Long): String = ContactPhoto.fingerprint(thumbnail(rawContactId))

    private fun ContentValues.putOptions(card: PimContactCard) {
        card.starred?.let { put(ContactsContract.RawContacts.STARRED, if (it) 1 else 0) }
        card.sendToVoicemail?.let { put(ContactsContract.RawContacts.SEND_TO_VOICEMAIL, if (it) 1 else 0) }
    }

    private fun readSims(rawContactId: Long): Map<String, Pair<String, String?>> {
        if (android.os.Build.VERSION.SDK_INT < 29) return emptyMap()
        return runCatching {
            context.contentResolver.query(ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data.DATA1) + SIM_COLUMNS,
                "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ? AND ${SIM_COLUMNS[0]} IS NOT NULL",
                arrayOf(rawContactId.toString(), ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE), null)?.use { cursor ->
                buildMap { while (cursor.moveToNext()) put(cursor.getString(0).orEmpty(), cursor.getString(1) to cursor.getString(2)) }
            }
        }.getOrNull().orEmpty()
    }

    /** Lignes que PIMSync ne peut pas synchroniser : identifiant → type. */
    private fun readUnportable(rawContactId: Long): Map<Long, String> = readExtras(rawContactId, inlineBlobs = false, blobs = mutableMapOf()).second

    /** Toutes les lignes sans champ à elles, telles quelles, et celles qui ne peuvent pas quitter ce téléphone. */
    private fun readExtras(rawContactId: Long, inlineBlobs: Boolean, blobs: MutableMap<String, ByteArray>): Pair<Map<Long, PimExtraRow>, Map<Long, String>> {
        val rows = linkedMapOf<Long, PimExtraRow>()
        val unportable = linkedMapOf<Long, String>()
        val columns = (1..VCardCodec.EXTRA_COLUMNS).map { "data$it" }
        checkNotNull(context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            (listOf(ContactsContract.Data._ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.IS_PRIMARY, ContactsContract.Data.IS_SUPER_PRIMARY) + columns).toTypedArray(),
            "${ContactsContract.Data.RAW_CONTACT_ID} = ?", arrayOf(rawContactId.toString()), ContactsContract.Data._ID
        )) { "Contacts ne répond pas." }.use { cursor ->
            while (cursor.moveToNext()) {
                val mimeType = cursor.getString(1).orEmpty()
                if (mimeType in DEDICATED_TYPES) continue
                val id = cursor.getLong(0)
                val row = runCatching {
                    val values = (1..VCardCodec.EXTRA_COLUMNS).associateWith { cursor.getString(it + 3).orEmpty() }.filterValues(String::isNotEmpty)
                    val bytes = readBlob(id)
                    if (bytes != null && !inlineBlobs) blobs[ContactBlob.reference(bytes)] = bytes
                    PimExtraRow(mimeType, values, if (cursor.getInt(3) != 0) 2 else if (cursor.getInt(2) != 0) 1 else 0,
                        if (bytes == null) "" else if (inlineBlobs) ContactBlob.inline(bytes) else ContactBlob.reference(bytes))
                }.getOrNull()
                if (row == null || !VCardCodec.isExtraType(mimeType) || !VCardCodec.isPortable(row)) unportable[id] = mimeType
                else if (row.blob.isNotEmpty() || row.columns.keys.any { it != 2 }) rows[id] = row
            }
        }
        return rows to unportable
    }

    /** À part, ligne par ligne : une grosse image ne doit pas empêcher de lire le reste de la fiche. */
    private fun readBlob(dataId: Long): ByteArray? = context.contentResolver.query(
        ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data.DATA15), "${ContactsContract.Data._ID} = ?", arrayOf(dataId.toString()), null
    )?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getBlob(0).takeIf { it.isNotEmpty() } else null }

    /**
     * [knownPrint] et [known] : dernière version synchronisée. Si la photo n'a pas changé depuis, on reprend celle du
     * journal : la relire et la recompresser donnerait à chaque téléphone une image un peu différente.
     */
    private fun readCard(rawContactId: Long, knownPrint: String? = null, known: PimContactCard? = null, inlineBlobs: Boolean = false): ReadContact {
        val thumbnail = thumbnail(rawContactId)
        val photo = if (known != null && knownPrint == ContactPhoto.fingerprint(thumbnail)) known.photo
            // Une photo présente mais illisible ne doit pas passer pour une photo retirée.
            else ContactPhoto.read(context, rawContactId, thumbnail).ifEmpty { if (thumbnail == null) "" else known?.photo.orEmpty() }
        val blobs = mutableMapOf<String, ByteArray>()
        val (rows, unportable) = readExtras(rawContactId, inlineBlobs, blobs)
        val leftBehind = unportable.mapValues { ContactCardFields.typeName(it.value) }.toMutableMap()
        if (thumbnail != null && photo.isEmpty()) leftBehind[0L] = ContactCardFields.typeName(ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE)
        val extras = mutableListOf<PimExtraRow>()
        var organizationDetails = emptyMap<Int, String>()
        var hasOrganization = false
        var displayName = ""
        var name = PimStructuredName()
        val phones = mutableListOf<PimLabeledValue>()
        val emails = mutableListOf<PimLabeledValue>()
        val addresses = mutableListOf<PimPostalAddress>()
        var organization = ""
        var department = ""
        var jobTitle = ""
        var birthday = ""
        val notes = mutableListOf<String>()
        val websites = mutableListOf<PimLabeledValue>()
        val categories = mutableListOf<String>()
        val groupTitles by lazy { readGroups(rawContactId) }
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Data.DATA2,
                ContactsContract.Data.DATA3, ContactsContract.Data.DATA4, ContactsContract.Data.DATA5,
                ContactsContract.Data.DATA6, ContactsContract.Data.DATA7, ContactsContract.Data.DATA8,
                ContactsContract.Data.DATA9, ContactsContract.Data.DATA10, ContactsContract.Data._ID,
                ContactsContract.Data.IS_PRIMARY, ContactsContract.Data.IS_SUPER_PRIMARY),
            "${ContactsContract.Data.RAW_CONTACT_ID} = ?",
            arrayOf(rawContactId.toString()),
            ContactsContract.Data._ID
        )?.use { cursor ->
            fun extra() { rows[cursor.getLong(11)]?.let { extras += it } }
            while (cursor.moveToNext()) {
                val mimeType = cursor.getString(0)
                if (mimeType !in DEDICATED_TYPES && mimeType != ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE &&
                    mimeType != ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE) {
                    extra()
                    continue
                }
                if (mimeType == ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE) continue
                val primary = if (cursor.getInt(13) != 0) 2 else if (cursor.getInt(12) != 0) 1 else null
                val value = cursor.getString(1).orEmpty()
                val type = typeName(cursor.getInt(2), cursor.getString(3), mimeType)
                val label = cursor.getString(3).orEmpty()
                val androidType = if (cursor.isNull(2)) null else preciseType(cursor.getInt(2), type, mimeType)
                when (mimeType) {
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> {
                        displayName = value
                        name = PimStructuredName(
                            family = cursor.getString(3).orEmpty(), given = cursor.getString(2).orEmpty(),
                            additional = cursor.getString(5).orEmpty(), prefix = cursor.getString(4).orEmpty(),
                            suffix = cursor.getString(6).orEmpty(),
                            phoneticGiven = cursor.getString(7).orEmpty(), phoneticMiddle = cursor.getString(8).orEmpty(),
                            phoneticFamily = cursor.getString(9).orEmpty()
                        )
                    }
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> if (value.isNotBlank()) phones += PimLabeledValue(value, type, label, androidType, primary)
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (value.isNotBlank()) emails += PimLabeledValue(value, type, label, androidType, primary, cursor.getString(4).orEmpty())
                    ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> {
                        // Android range la rue en DATA4, la boîte postale en DATA5 et le quartier en DATA6.
                        val address = PimPostalAddress(
                            type, label, poBox = cursor.getString(5).orEmpty(), extended = cursor.getString(6).orEmpty(),
                            street = cursor.getString(4).orEmpty(), city = cursor.getString(7).orEmpty(), region = cursor.getString(8).orEmpty(),
                            postcode = cursor.getString(9).orEmpty(), country = cursor.getString(10).orEmpty()
                        )
                        if (address.formatted.isNotBlank()) addresses += address
                        else if (value.isNotBlank()) addresses += address.copy(street = value)
                    }
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> if (hasOrganization) extra() else {
                        hasOrganization = true
                        organization = value
                        jobTitle = cursor.getString(4).orEmpty()
                        department = cursor.getString(5).orEmpty()
                        organizationDetails = rows[cursor.getLong(11)]?.columns.orEmpty()
                            .filter { (column, text) -> column != 1 && column != 4 && column != 5 && !(column == 2 && (text == "1" || text == "0")) }
                    }
                    ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE -> if (cursor.getInt(2) == ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY && birthday.isBlank()) birthday = value else extra()
                    ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> if (value.isNotBlank()) notes += value
                    ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE -> if (value.isNotBlank()) websites += PimLabeledValue(value, type, label, androidType)
                    ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE -> value.toLongOrNull()
                        ?.let(groupTitles::get)?.let(categories::add)
                    else -> extra()
                }
            }
        }
        var starred: Boolean? = null
        var sendToVoicemail: Boolean? = null
        var phoneOnly = PhoneOnly()
        context.contentResolver.query(
            ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawContactId),
            arrayOf(ContactsContract.RawContacts.STARRED, ContactsContract.RawContacts.SEND_TO_VOICEMAIL,
                ContactsContract.RawContacts.CUSTOM_RINGTONE, ContactsContract.RawContacts.PINNED), null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                starred = if (cursor.getInt(0) != 0) true else null
                sendToVoicemail = if (cursor.getInt(1) != 0) true else null
                phoneOnly = PhoneOnly(cursor.getString(2), cursor.getInt(3), if (inlineBlobs) readSims(rawContactId) else emptyMap())
            }
        }
        val card = PimContactCard(displayName, phones.map { it.value }, emails.map { it.value }, name, phones, emails, addresses,
            organization, department, jobTitle, birthday, notes, websites, categories, photo, extras, organizationDetails, starred, sendToVoicemail)
        return ReadContact(card, blobs, leftBehind, phoneOnly)
    }

    private fun ensureCategoryGroup(account: Account, category: String): Long {
        val resolver = context.contentResolver
        val selection = "${ContactsContract.Groups.ACCOUNT_NAME} = ? AND ${ContactsContract.Groups.ACCOUNT_TYPE} = ? AND ${ContactsContract.Groups.TITLE} = ?"
        val args = arrayOf(account.name, account.type, category)
        resolver.query(ContactsContract.Groups.CONTENT_URI, arrayOf(ContactsContract.Groups._ID), selection, args, null)
            ?.use { if (it.moveToFirst()) return it.getLong(0) }
        val values = android.content.ContentValues().apply {
            put(ContactsContract.Groups.ACCOUNT_NAME, account.name)
            put(ContactsContract.Groups.ACCOUNT_TYPE, account.type)
            put(ContactsContract.Groups.TITLE, category)
            put(ContactsContract.Groups.GROUP_VISIBLE, 1)
            put(ContactsContract.Groups.SHOULD_SYNC, 1)
        }
        return resolver.insert(syncAdapterUri(ContactsContract.Groups.CONTENT_URI), values)
            ?.lastPathSegment?.toLongOrNull()
            ?: error("Impossible de créer le groupe de contacts '$category'.")
    }

    /**
     * Libellé [SHARED_LABEL] au début de la synchro. SYNC3 d'une fiche garde le groupe où PIMSync l'a rangée, écrit en même
     * temps que le libellé : la différence entre les deux est donc un geste de l'utilisateur.
     */
    private class SharedLabel(val group: Long?, val labelled: Set<Long>, val added: Set<Long>, val removed: Set<Long>)

    private fun labelRows(groupId: Long): List<Pair<Long, Long>> = checkNotNull(context.contentResolver.query(
        syncAdapterUri(ContactsContract.Data.CONTENT_URI), arrayOf(ContactsContract.Data._ID, ContactsContract.Data.RAW_CONTACT_ID),
        "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.DATA1} = ?",
        arrayOf(ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE, groupId.toString()), null
    )) { "Contacts ne répond pas." }.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0) to c.getLong(1)) } }

    private fun sharedGroups(account: Account): List<Triple<Long, Boolean, String?>> = checkNotNull(context.contentResolver.query(
        syncAdapterUri(ContactsContract.Groups.CONTENT_URI), arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.DELETED, ContactsContract.Groups.SYNC2),
        "${ContactsContract.Groups.ACCOUNT_NAME} = ? AND ${ContactsContract.Groups.ACCOUNT_TYPE} = ? AND ${ContactsContract.Groups.SYNC1} = ?",
        arrayOf(account.name, account.type, SHARED_GROUP), ContactsContract.Groups._ID
    )) { "Contacts ne répond pas." }.use { c -> buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getInt(1) != 0, c.getString(2))) } }

    private fun readSharedLabel(account: Account): SharedLabel {
        // Libellé entier supprimé, ou posé par la 0.4.68 qui ne notait rien : aucun geste à en déduire, il sera refait.
        val (group, _, tracked) = sharedGroups(account).firstOrNull { !it.second } ?: return SharedLabel(null, emptySet(), emptySet(), emptySet())
        val labelled = labelRows(group).map { it.second }.toSet()
        if (tracked != LABEL_TRACKED) return SharedLabel(group, labelled, emptySet(), emptySet())
        val rows = readRows(account, "${ContactsContract.RawContacts.DELETED} = 0")
        return SharedLabel(group, labelled,
            added = rows.filter { it.id in labelled && it.label != group.toString() }.map { it.id }.toSet(),
            // Retirer un libellé rend la fiche « sale » : sans cela, il manque pour une autre raison et le partage continue.
            removed = rows.filter { it.id !in labelled && it.label == group.toString() && it.dirty }.map { it.id }.toSet())
    }

    /** Ajouter le libellé partage en lecture seule, l'enlever arrête le partage. Un contact déjà partagé garde son réglage. */
    private fun applySharedLabel(account: Account, engine: PimSyncEngine, label: SharedLabel) {
        if (label.added.isEmpty() && label.removed.isEmpty() || SharedIdentity.read(engine) == null) return
        for (row in readRows(account, "${ContactsContract.RawContacts.DELETED} = 0 AND ${ContactsContract.RawContacts.SOURCE_ID} IS NOT NULL")) {
            val share = if (row.id in label.added) true else if (row.id in label.removed) false else continue
            val id = row.sourceId?.takeIf(PimSyncObjects::isContact)?.let(ShareMark::id) ?: continue
            if (ShareMark.of(engine.inspect(id)).shared == share) continue
            engine.upsert(id, (if (share) ShareMark(true, editable = false, notes = false) else ShareMark(false)).encode())
        }
    }

    /**
     * Range les contacts partagés sous le libellé [SHARED_LABEL] de l'appli Contacts. Ce libellé reste sur ce téléphone :
     * [readGroups] l'ignore, donc il ne va ni dans le journal, ni chez les proches, ni dans un export. Il existe, même vide,
     * dès que le partage est réglé. Un geste fait pendant la synchro attend la suivante.
     */
    private fun showSharedLabel(account: Account, all: List<ObjectInspection>, before: SharedLabel) {
        val resolver = context.contentResolver
        val byId = all.associateBy { it.objectId }
        val ready = (byId[SharedIds.IDENTITY]?.state ?: ObjectState.Missing).let { it is ObjectState.Current || it is ObjectState.Conflict }
        val groupsUri = syncAdapterUri(ContactsContract.Groups.CONTENT_URI)
        val dataUri = syncAdapterUri(ContactsContract.Data.CONTENT_URI)
        // Repéré par SYNC1, pour le retrouver si l'utilisateur l'a renommé ; supprimé par lui, il est refait à neuf.
        val (alive, gone) = sharedGroups(account).partition { ready && !it.second }
        for ((id) in gone + alive.drop(1)) {
            labelRows(id).forEach { (data) -> resolver.delete(dataUri, "${ContactsContract.Data._ID} = ?", arrayOf(data.toString())) }
            resolver.delete(groupsUri, "${ContactsContract.Groups._ID} = ?", arrayOf(id.toString()))
        }
        if (!ready) return
        val groupId = alive.firstOrNull()?.first ?: resolver.insert(groupsUri, ContentValues().apply {
            put(ContactsContract.Groups.ACCOUNT_NAME, account.name)
            put(ContactsContract.Groups.ACCOUNT_TYPE, account.type)
            put(ContactsContract.Groups.TITLE, SHARED_LABEL)
            put(ContactsContract.Groups.SYNC1, SHARED_GROUP)
            put(ContactsContract.Groups.GROUP_VISIBLE, 1)
            put(ContactsContract.Groups.SHOULD_SYNC, 1)
        })?.lastPathSegment?.toLongOrNull() ?: error("Android a refusé le libellé « $SHARED_LABEL ».")
        val present = labelRows(groupId).groupBy({ it.second }, { it.first })
        val rawUri = syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI)
        for (row in readRows(account, "${ContactsContract.RawContacts.DELETED} = 0 AND ${ContactsContract.RawContacts.SOURCE_ID} IS NOT NULL")) {
            val shared = PimSyncObjects.isContact(row.sourceId.orEmpty()) && ShareMark.of(byId[ShareMark.id(row.sourceId.orEmpty())]).shared
            val lines = present[row.id].orEmpty()
            val placed = row.label == groupId.toString()
            if (shared == lines.isNotEmpty() && shared == placed) continue
            val during = before.group == groupId && if (lines.isEmpty()) placed && row.id in before.labelled else !placed && row.id !in before.labelled
            if (during) continue
            val operations = arrayListOf<ContentProviderOperation>()
            if (!shared) lines.forEach { operations += ContentProviderOperation.newDelete(dataUri).withSelection("${ContactsContract.Data._ID} = ?", arrayOf(it.toString())).build() }
            else if (lines.isEmpty()) operations += ContentProviderOperation.newInsert(dataUri)
                .withValue(ContactsContract.Data.RAW_CONTACT_ID, row.id)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.Data.DATA1, groupId).build()
            operations += ContentProviderOperation.newUpdate(rawUri).withSelection("${ContactsContract.RawContacts._ID} = ?", arrayOf(row.id.toString()))
                .withValue(ContactsContract.RawContacts.SYNC3, if (shared) groupId.toString() else null).build()
            resolver.applyBatch(ContactsContract.AUTHORITY, operations)
        }
        resolver.update(groupsUri, ContentValues().apply {
            put(ContactsContract.Groups.TITLE, SHARED_LABEL)
            put(ContactsContract.Groups.SYNC2, LABEL_TRACKED)
        }, "${ContactsContract.Groups._ID} = ? AND (${ContactsContract.Groups.TITLE} != ? OR ${ContactsContract.Groups.SYNC2} IS NULL)",
            arrayOf(groupId.toString(), SHARED_LABEL))
    }

    /** Groupes (libellés) de la fiche, sauf ceux qu'Android ou le compte gèrent eux-mêmes (« Mes contacts », favoris). */
    private fun readGroups(rawContactId: Long): Map<Long, String> {
        val groups = mutableMapOf<Long, String>()
        val account = context.contentResolver.query(
            ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawContactId), arrayOf(ContactsContract.RawContacts.ACCOUNT_TYPE), null, null, null
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
        context.contentResolver.query(
            ContactsContract.Groups.CONTENT_URI,
            arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE, ContactsContract.Groups.SYSTEM_ID,
                ContactsContract.Groups.AUTO_ADD, ContactsContract.Groups.FAVORITES, ContactsContract.Groups.SYNC1),
            if (account == null) "${ContactsContract.Groups.ACCOUNT_TYPE} IS NULL" else "${ContactsContract.Groups.ACCOUNT_TYPE} = ?",
            if (account == null) null else arrayOf(account),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (account == PimSyncAccount.ACCOUNT_TYPE && cursor.getString(5) == SHARED_GROUP) continue
                val managed = !cursor.getString(2).isNullOrEmpty() || cursor.getInt(3) != 0 || cursor.getInt(4) != 0
                if (!managed || PimSyncAccount.isOurs(account)) groups[cursor.getLong(0)] = cursor.getString(1).orEmpty()
            }
        }
        return groups
    }

    /** Type Android à garder tel quel parce que [name] ne le décrit pas (télécopie, principal, page d'accueil…). */
    private fun preciseType(type: Int, name: String, mimeType: String): Int? = type.takeIf {
        name == "other" && type != 0 && type != when (mimeType) {
            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> ContactsContract.CommonDataKinds.Email.TYPE_OTHER
            else -> ContactsContract.CommonDataKinds.Website.TYPE_OTHER
        }
    }

    private fun contactType(type: String, kind: String): Int = when (kind) {
        "phone" -> when (type.lowercase()) {
            "mobile", "cell" -> ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
            "home" -> ContactsContract.CommonDataKinds.Phone.TYPE_HOME
            "work" -> ContactsContract.CommonDataKinds.Phone.TYPE_WORK
            "custom" -> ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM
            else -> ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
        }
        "email" -> when (type.lowercase()) {
            "mobile", "cell" -> ContactsContract.CommonDataKinds.Email.TYPE_MOBILE
            "home" -> ContactsContract.CommonDataKinds.Email.TYPE_HOME
            "work" -> ContactsContract.CommonDataKinds.Email.TYPE_WORK
            "custom" -> ContactsContract.CommonDataKinds.Email.TYPE_CUSTOM
            else -> ContactsContract.CommonDataKinds.Email.TYPE_OTHER
        }
        else -> when (type.lowercase()) {
            "home" -> ContactsContract.CommonDataKinds.StructuredPostal.TYPE_HOME
            "work" -> ContactsContract.CommonDataKinds.StructuredPostal.TYPE_WORK
            "custom" -> ContactsContract.CommonDataKinds.StructuredPostal.TYPE_CUSTOM
            else -> ContactsContract.CommonDataKinds.StructuredPostal.TYPE_OTHER
        }
    }

    private fun typeName(type: Int, label: String?, mimeType: String): String = when (mimeType) {
        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> when (type) {
            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "mobile"
            ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "home"
            ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "work"
            ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM -> "custom"
            else -> "other"
        }
        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> when (type) {
            ContactsContract.CommonDataKinds.Email.TYPE_MOBILE -> "mobile"
            ContactsContract.CommonDataKinds.Email.TYPE_HOME -> "home"
            ContactsContract.CommonDataKinds.Email.TYPE_WORK -> "work"
            ContactsContract.CommonDataKinds.Email.TYPE_CUSTOM -> "custom"
            else -> "other"
        }
        ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> when (type) {
            ContactsContract.CommonDataKinds.StructuredPostal.TYPE_HOME -> "home"
            ContactsContract.CommonDataKinds.StructuredPostal.TYPE_WORK -> "work"
            ContactsContract.CommonDataKinds.StructuredPostal.TYPE_CUSTOM -> "custom"
            else -> "other"
        }
        else -> "other"
    }

    /** Fiches du compte PIMSync ; [selection] ne contient aucune valeur extérieure. */
    private fun readRows(account: Account, selection: String): List<RawContactRow> =
        checkNotNull(context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(
                ContactsContract.RawContacts._ID,
                ContactsContract.RawContacts.SOURCE_ID,
                ContactsContract.RawContacts.DIRTY,
                ContactsContract.RawContacts.DELETED,
                ContactsContract.RawContacts.SYNC1,
                ContactsContract.RawContacts.SYNC2,
                ContactsContract.RawContacts.VERSION,
                ContactsContract.RawContacts.SYNC3
            ),
            "${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND ${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND $selection",
            arrayOf(account.name, account.type),
            ContactsContract.RawContacts._ID
        )) { "Contacts ne répond pas." }.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toRow()) } }

    private fun ensureUngroupedContactsVisible(account: Account) {
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(ContactsContract.Settings.ACCOUNT_NAME, account.name)
            put(ContactsContract.Settings.ACCOUNT_TYPE, account.type)
            put(ContactsContract.Settings.UNGROUPED_VISIBLE, 1)
        }
        val existing = resolver.query(
            ContactsContract.Settings.CONTENT_URI,
            arrayOf(ContactsContract.Settings.ACCOUNT_NAME),
            "${ContactsContract.Settings.ACCOUNT_NAME} = ? AND ${ContactsContract.Settings.ACCOUNT_TYPE} = ?",
            arrayOf(account.name, account.type),
            null
        )?.use { it.moveToFirst() } ?: false
        if (existing) {
            resolver.update(
                syncAdapterUri(ContactsContract.Settings.CONTENT_URI),
                values,
                "${ContactsContract.Settings.ACCOUNT_NAME} = ? AND ${ContactsContract.Settings.ACCOUNT_TYPE} = ?",
                arrayOf(account.name, account.type)
            )
        } else {
            resolver.insert(syncAdapterUri(ContactsContract.Settings.CONTENT_URI), values)
        }
    }

    private fun Cursor.toRow() = RawContactRow(
        id = getLong(0),
        sourceId = getString(1),
        dirty = getInt(2) != 0,
        deleted = getInt(3) != 0,
        syncVersion = getString(4),
        mark = getString(5),
        localVersion = getLong(6),
        label = getString(7)
    )

    private fun decodeVersion(value: String?): VersionVector {
        if (value.isNullOrBlank()) return VersionVector()
        val json = JSONObject(value)
        return VersionVector(json.keys().asSequence().associateWith { json.getLong(it) })
    }

    private fun encodeVersion(version: VersionVector): String = JSONObject().apply {
        version.counters.forEach { (device, counter) -> put(device, counter) }
    }.toString()

    private fun syncAdapterUri(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(ContactsContract.RawContacts.ACCOUNT_NAME, target.name)
        .appendQueryParameter(ContactsContract.RawContacts.ACCOUNT_TYPE, target.type)
        .build()

    private data class RawContactRow(
        val id: Long,
        val sourceId: String?,
        val dirty: Boolean,
        val deleted: Boolean,
        val syncVersion: String?,
        /** Format à jour sur ce téléphone et empreinte de la photo (« 3:… ») ; nul avant la 0.3. Voir [MARK]. */
        val mark: String?,
        /** Compteur d'Android, augmenté à chaque modification de la fiche. */
        val localVersion: Long,
        /** SYNC3, posé par PIMSync : groupe du libellé « 👥 Partagé », ou texte du libellé pour une fiche reçue d'un proche. */
        val label: String?
    ) {
        val level: Int get() = mark?.takeWhile(Char::isDigit)?.toIntOrNull() ?: 1
        val waiting: Boolean get() = mark?.startsWith(WAITING) == true
        val photoPrint: String? get() = mark?.substringAfter(':')
    }

    companion object {
        /** Début de SYNC2 : la fiche a tout ce que le format actuel sait garder. */
        private const val MARK = "3:"
        /** Idem, mais une image n'est pas encore arrivée par Syncthing. */
        private const val WAITING = "3w:"
        /** Libellé des contacts partagés, et sa marque dans Groups.SYNC1. Propres à ce téléphone. */
        private const val SHARED_LABEL = "👥 Partagé"
        private const val SHARED_GROUP = "pimsync-shared"
        /** Groups.SYNC2 : SYNC3 des fiches est tenu à jour, les gestes de l'utilisateur se lisent. */
        private const val LABEL_TRACKED = "1"
        /** Types lus dans un champ à eux par [readCard]. */
        private val DEDICATED_TYPES = setOf(
            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE
        )
        /** Data.PREFERRED_PHONE_ACCOUNT_COMPONENT_NAME et _ID, depuis Android 10. */
        private val SIM_COLUMNS = arrayOf("preferred_phone_account_component_name", "preferred_phone_account_id")
        private const val TAG = "PimSyncContactSync"
    }
}
