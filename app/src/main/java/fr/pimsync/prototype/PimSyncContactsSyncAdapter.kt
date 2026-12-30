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
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.SnapshotStore
import fr.pimsync.engine.VersionVector
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

class PimSyncContactsSyncAdapter(private val context: Context) : AbstractThreadedSyncAdapter(context, true, false) {
    override fun onPerformSync(
        account: Account,
        extras: Bundle,
        authority: String,
        provider: ContentProviderClient,
        syncResult: SyncResult
    ) = Busy.sync(authority, "Synchronisation des contacts…") {
            JournalLock.write { synchronize(account, syncResult) }
            PimSyncSchedule.noteRun(context, authority, extras)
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
            val store = SnapshotStore(SafOperationStore(context, root, deviceId))
            val journalRead = store.readAll()
            check(journalRead.invalidRecords.isEmpty()) {
                "Le journal contient un fichier incomplet ou écrit par une version plus récente de PIMSync. " +
                    "Attendez la fin de Syncthing ou mettez l’application à jour, puis relancez la synchronisation."
            }
            val engine = PimSyncEngine(store, deviceId)
            uploadAndroidChanges(account, engine)
            downloadPimSyncContacts(account, engine, deviceId)
            completeOlderContacts(account, engine)
            ensureUngroupedContactsVisible(account)
            val allInspections = engine.inspectAll()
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

    private fun uploadAndroidChanges(account: Account, engine: PimSyncEngine) {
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
            val known = history.firstOrNull { it.version == base && it.payload != null }
            val knownCard = known?.let { ContactPayload.read(it, history) }
            val local = readCard(row.id, row.photoMark, knownCard)
            val older = row.photoMark == null && known != null
            val card = if (older) ContactPayload.repairLocal(local, known!!, knownCard!!) else local
            if (knownCard != null && ContactPayload.same(card, knownCard)) {
                // Android a signalé la fiche, mais rien de partagé n'a changé (favori, sonnerie…) : pas de nouvelle version,
                // qui pourrait créer un conflit pour rien.
                markSynced(row, objectId, base, if (older) null else photoMark(row.id))
                continue
            }
            val operation = engine.upsertFromBase(objectId, VCardCodec.encode(card), base)
            // Si la fiche vient d'être modifiée à nouveau, elle reste à envoyer et la correction attendra la synchro suivante.
            if (card == local || !replaceRawContact(account, row, objectId, card, operation.version)) {
                markSynced(row, objectId, operation.version, photoMark(row.id))
            }
        }
    }

    /** Note la version envoyée. La fiche ne redevient « propre » que si personne ne l'a modifiée depuis sa lecture. */
    private fun markSynced(row: RawContactRow, objectId: String, version: VersionVector, photoMark: String?) {
        val uri = syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI)
        val values = ContentValues().apply {
            put(ContactsContract.RawContacts.SOURCE_ID, objectId)
            put(ContactsContract.RawContacts.SYNC1, encodeVersion(version))
            put(ContactsContract.RawContacts.SYNC2, photoMark)
        }
        val clean = ContentValues(values).apply { put(ContactsContract.RawContacts.DIRTY, 0) }
        val updated = context.contentResolver.update(
            uri, clean, "${ContactsContract.RawContacts._ID} = ? AND ${ContactsContract.RawContacts.VERSION} = ?",
            arrayOf(row.id.toString(), row.localVersion.toString())
        )
        if (updated == 0) context.contentResolver.update(uri, values, "${ContactsContract.RawContacts._ID} = ?", arrayOf(row.id.toString()))
    }

    private fun downloadPimSyncContacts(account: Account, engine: PimSyncEngine, ownDeviceId: String) {
        val local = readRows(account, "${ContactsContract.RawContacts.SOURCE_ID} IS NOT NULL").groupBy { it.sourceId }
        for (inspection in engine.inspectAll().filter { PimSyncObjects.isContact(it.objectId) }) {
            val existing = local[inspection.objectId]?.first()
            when (val state = inspection.state) {
                is ObjectState.Current -> {
                    if (existing?.dirty == true) continue
                    if (existing == null || decodeVersion(existing.syncVersion) != state.operation.version) {
                        val received = ContactPayload.read(state.operation, inspection.history)
                        // Une ancienne version n'écrit ni photo ni surnom au journal : on garde ceux de ce téléphone,
                        // et completeOlderContacts les partagera.
                        val mayLackFields = existing != null && (existing.photoMark == null || VCardCodec.isLegacy(state.operation.payload.orEmpty()))
                        val card = if (mayLackFields) ContactPayload.keepLocalExtras(received, readCard(existing!!.id)) else received
                        replaceRawContact(account, existing, inspection.objectId, card, state.operation.version,
                            incomplete = ContactPayload.hasMore(card, received))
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
                        replaceRawContact(account, null, inspection.objectId, ContactPayload.read(shown, inspection.history), shown.version)
                    }
                }
                ObjectState.Missing -> Unit
            }
        }
    }

    /**
     * Une seule fois par fiche, après le passage à la 0.3 : corrige ici les adresses décalées par l'ancienne version et
     * envoie au journal la photo et les champs que seul ce téléphone possède. Les autres fiches ne sont pas réécrites,
     * pour que deux téléphones mis à jour en même temps ne créent pas de conflits.
     */
    private fun completeOlderContacts(account: Account, engine: PimSyncEngine) {
        val rows = readRows(account, "${ContactsContract.RawContacts.SYNC2} IS NULL AND ${ContactsContract.RawContacts.DIRTY} = 0 AND " +
            "${ContactsContract.RawContacts.DELETED} = 0 AND ${ContactsContract.RawContacts.SOURCE_ID} IS NOT NULL")
        if (rows.isEmpty()) return
        val journal: Map<String, ObjectInspection> = engine.inspectAll().associateBy { it.objectId }
        for (row in rows) {
            val inspection = journal[row.sourceId] ?: continue
            val operation = (inspection.state as? ObjectState.Current)?.operation ?: continue
            if (!PimSyncObjects.isContact(inspection.objectId) || decodeVersion(row.syncVersion) != operation.version) continue
            val local = readCard(row.id)
            val shared = ContactPayload.read(operation, inspection.history)
            val card = ContactPayload.repairLocal(local, operation, shared)
            val version = if (ContactPayload.hasMore(card, shared)) {
                engine.upsertFromBase(inspection.objectId, VCardCodec.encode(card), operation.version).version
            } else {
                operation.version
            }
            if (card == local || !replaceRawContact(account, row, inspection.objectId, card, version)) {
                markSynced(row, inspection.objectId, version, photoMark(row.id))
            }
        }
    }

    /**
     * Ajoute une fiche au compte PIMSync comme si l'utilisateur l'avait créée dans Contacts :
     * elle reste « sale » et le prochain sync l'inscrit au journal (import d'un autre compte ou d'un .vcf).
     */
    fun insertLocalContact(card: PimContactCard, starred: Boolean = false) {
        replaceRawContact(PimSyncAccount.account(), null, null, card.copy(photo = ContactPhoto.normalize(card.photo)), null, starred = starred)
    }

    /** Lit une fiche de n'importe quel compte (Google, SIM, téléphone…) pour l'importer dans PIMSync. */
    fun readCardForImport(rawContactId: Long): PimContactCard = readCard(rawContactId)

    /**
     * [objectId] et [version] nuls : nouvelle fiche locale, que le prochain sync enverra au journal.
     * [incomplete] : la fiche contient des champs absents du journal, que [completeOlderContacts] doit envoyer.
     * Renvoie faux, sans rien écrire, si la fiche a été modifiée depuis la lecture de [existing].
     */
    private fun replaceRawContact(
        account: Account,
        existing: RawContactRow?,
        objectId: String?,
        card: PimContactCard,
        version: VersionVector?,
        incomplete: Boolean = false,
        starred: Boolean = false
    ): Boolean {
        val rawContactId = existing?.id
        val operations = arrayListOf<ContentProviderOperation>()
        val rawUri = syncAdapterUri(ContactsContract.RawContacts.CONTENT_URI)
        val dataUri = syncAdapterUri(ContactsContract.Data.CONTENT_URI)
        val rawIndex = if (rawContactId == null) {
            val insert = ContentProviderOperation.newInsert(rawUri)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, account.name)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, account.type)
            operations += if (objectId != null && version != null) {
                insert.withValue(ContactsContract.RawContacts.SOURCE_ID, objectId)
                    .withValue(ContactsContract.RawContacts.SYNC1, encodeVersion(version))
                    .withValue(ContactsContract.RawContacts.DIRTY, 0)
                    .build()
            } else {
                insert.withValue(ContactsContract.RawContacts.DIRTY, 1)
                    .withValue(ContactsContract.RawContacts.STARRED, if (starred) 1 else 0).build()
            }
            0
        } else {
            checkNotNull(objectId); checkNotNull(version)
            operations += ContentProviderOperation.newAssertQuery(rawUri)
                .withSelection("${ContactsContract.RawContacts._ID} = ? AND ${ContactsContract.RawContacts.VERSION} = ?",
                    arrayOf(rawContactId.toString(), existing.localVersion.toString()))
                .withExpectedCount(1)
                .build()
            operations += ContentProviderOperation.newDelete(dataUri)
                .withSelection("${ContactsContract.Data.RAW_CONTACT_ID} = ?", arrayOf(rawContactId.toString()))
                .build()
            operations += ContentProviderOperation.newUpdate(rawUri)
                .withSelection("${ContactsContract.RawContacts._ID} = ?", arrayOf(rawContactId.toString()))
                .withValue(ContactsContract.RawContacts.SOURCE_ID, objectId)
                .withValue(ContactsContract.RawContacts.SYNC1, encodeVersion(version))
                .withValue(ContactsContract.RawContacts.SYNC2, null)
                .withValue(ContactsContract.RawContacts.DIRTY, 0)
                .build()
            -1
        }

        fun addData(
            mimeType: String,
            value: String,
            type: Int? = null,
            label: String? = null,
            extraValues: Map<String, String> = emptyMap(),
            photo: ByteArray? = null
        ) {
            val builder = ContentProviderOperation.newInsert(dataUri)
                .withValue(ContactsContract.Data.MIMETYPE, mimeType)
            if (type != null) builder.withValue(ContactsContract.Data.DATA2, type)
            if (label != null) builder.withValue(ContactsContract.Data.DATA3, label)
            extraValues.forEach { (column, fieldValue) -> builder.withValue(column, fieldValue) }
            if (value.isNotEmpty()) builder.withValue(ContactsContract.Data.DATA1, value)
            if (photo != null) builder.withValue(ContactsContract.CommonDataKinds.Photo.PHOTO, photo)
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
                    ContactsContract.CommonDataKinds.StructuredName.SUFFIX to name.suffix
                )
            )
        }
        val phones = card.typedPhones.ifEmpty { card.phones.map { PimLabeledValue(it) } }
        phones.forEach { addData(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, it.value, it.androidType ?: contactType(it.type, "phone"), it.label.takeIf(String::isNotBlank)) }
        val emails = card.typedEmails.ifEmpty { card.emails.map { PimLabeledValue(it) } }
        emails.forEach { addData(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, it.value, it.androidType ?: contactType(it.type, "email"), it.label.takeIf(String::isNotBlank)) }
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
        if (card.organization.isNotBlank() || card.jobTitle.isNotBlank()) {
            addData(
                ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                card.organization,
                ContactsContract.CommonDataKinds.Organization.TYPE_WORK,
                extraValues = mapOf(
                    ContactsContract.CommonDataKinds.Organization.TITLE to card.jobTitle,
                    ContactsContract.CommonDataKinds.Organization.DEPARTMENT to card.department
                )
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
        card.extras.filter { it.mimeType in VCardCodec.EXTRA_TYPES }.forEach { extra ->
            addData(extra.mimeType, "", extraValues = extra.columns.filterKeys { it in 1..10 }.mapKeys { "data${it.key}" })
        }
        ContactPhoto.decode(card.photo)?.let { addData(ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE, "", photo = it) }
        val results = try {
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
        } catch (error: OperationApplicationException) {
            if (existing == null) throw error
            Log.i(TAG, "Fiche ${existing.id} modifiée pendant la synchro : reprise à la suivante")
            return false
        }
        if (objectId != null && !incomplete) {
            // Android vient de recalculer la vignette : son empreinte dira plus tard si la photo a été changée ici.
            val id = rawContactId ?: ContentUris.parseId(checkNotNull(results[0].uri))
            context.contentResolver.update(rawUri, ContentValues().apply { put(ContactsContract.RawContacts.SYNC2, photoMark(id)) },
                "${ContactsContract.RawContacts._ID} = ?", arrayOf(id.toString()))
        }
        return true
    }

    private fun thumbnail(rawContactId: Long): ByteArray? = context.contentResolver.query(
        ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Photo.PHOTO),
        "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
        arrayOf(rawContactId.toString(), ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE), null
    )?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getBlob(0) else null }

    /** Valeur de SYNC2 : la fiche est passée au format 0.3, avec l'empreinte de sa photo telle qu'Android l'a rangée. */
    private fun photoMark(rawContactId: Long): String = "2:" + ContactPhoto.fingerprint(thumbnail(rawContactId))

    /**
     * [knownMark] et [known] : dernière version synchronisée. Si la photo n'a pas changé depuis, on reprend celle du
     * journal : la relire et la recompresser donnerait à chaque téléphone une image un peu différente.
     */
    private fun readCard(rawContactId: Long, knownMark: String? = null, known: PimContactCard? = null): PimContactCard {
        val thumbnail = thumbnail(rawContactId)
        val photo = if (known != null && knownMark == "2:" + ContactPhoto.fingerprint(thumbnail)) known.photo
            // Une photo présente mais illisible ne doit pas passer pour une photo retirée.
            else ContactPhoto.read(context, rawContactId, thumbnail).ifEmpty { if (thumbnail == null) "" else known?.photo.orEmpty() }
        val extras = mutableListOf<PimExtraRow>()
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
        val groupTitles = readCategoryGroups()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Data.DATA2,
                ContactsContract.Data.DATA3, ContactsContract.Data.DATA4, ContactsContract.Data.DATA5,
                ContactsContract.Data.DATA6, ContactsContract.Data.DATA7, ContactsContract.Data.DATA8,
                ContactsContract.Data.DATA9, ContactsContract.Data.DATA10),
            "${ContactsContract.Data.RAW_CONTACT_ID} = ?",
            arrayOf(rawContactId.toString()),
            ContactsContract.Data._ID
        )?.use { cursor ->
            fun extra() {
                val columns = (1..10).associateWith { cursor.getString(it).orEmpty() }.filterValues(String::isNotEmpty)
                if (columns.keys.any { it != 2 }) extras += PimExtraRow(cursor.getString(0), columns)
            }
            while (cursor.moveToNext()) {
                val mimeType = cursor.getString(0)
                // Photo et données propres à d'autres applications : leurs colonnes ne sont pas toujours du texte.
                if (mimeType !in READ_TYPES) continue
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
                            suffix = cursor.getString(6).orEmpty()
                        )
                    }
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> if (value.isNotBlank()) phones += PimLabeledValue(value, type, label, androidType)
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (value.isNotBlank()) emails += PimLabeledValue(value, type, label, androidType)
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
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> if (organization.isNotBlank() || jobTitle.isNotBlank() || department.isNotBlank()) extra() else {
                        organization = value
                        jobTitle = cursor.getString(4).orEmpty()
                        department = cursor.getString(5).orEmpty()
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
        return PimContactCard(displayName, phones.map { it.value }, emails.map { it.value }, name, phones, emails, addresses,
            organization, department, jobTitle, birthday, notes, websites, categories, photo, extras)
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

    private fun readCategoryGroups(): Map<Long, String> {
        val groups = mutableMapOf<Long, String>()
        context.contentResolver.query(
            ContactsContract.Groups.CONTENT_URI,
            arrayOf(ContactsContract.Groups._ID, ContactsContract.Groups.TITLE),
            "${ContactsContract.Groups.ACCOUNT_TYPE} = ?",
            arrayOf(PimSyncAccount.ACCOUNT_TYPE),
            null
        )?.use { cursor -> while (cursor.moveToNext()) groups[cursor.getLong(0)] = cursor.getString(1).orEmpty() }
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
                ContactsContract.RawContacts.VERSION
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
        photoMark = getString(5),
        localVersion = getLong(6)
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
        .appendQueryParameter(ContactsContract.RawContacts.ACCOUNT_NAME, PimSyncAccount.ACCOUNT_NAME)
        .appendQueryParameter(ContactsContract.RawContacts.ACCOUNT_TYPE, PimSyncAccount.ACCOUNT_TYPE)
        .build()

    private data class RawContactRow(
        val id: Long,
        val sourceId: String?,
        val dirty: Boolean,
        val deleted: Boolean,
        val syncVersion: String?,
        /** Voir [photoMark] ; nul tant que la fiche n'a pas été relue par la version 0.3. */
        val photoMark: String?,
        /** Compteur d'Android, augmenté à chaque modification de la fiche. */
        val localVersion: Long
    )

    companion object {
        private val READ_TYPES = VCardCodec.EXTRA_TYPES + setOf(
            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE
        )
        private const val TAG = "PimSyncContactSync"
    }
}
