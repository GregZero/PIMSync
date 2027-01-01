package fr.pimsync.prototype

import fr.pimsync.engine.Ancestry
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationKind
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.VersionVector

/**
 * Tient Commun à jour avec ce que l'utilisateur partage, et ramène dans Personnel ce que ses proches ont modifié avec le
 * mot de passe. Une modification croisée devient un conflit de Personnel, à régler comme les autres.
 *
 * Chaque publication cite les opérations de Personnel dont elle vient. Un appareil qui ne les a pas encore reçues est en
 * retard sur un autre appareil du même utilisateur : il attend, sinon il republierait une ancienne version.
 * [force] : ne pas attendre (Personnel recréé, opérations citées perdues pour de bon).
 * [calendarKey] : clé d'un agenda protégé, si son mot de passe a été saisi sur ce téléphone.
 */
class SharedPublisher(
    private val personal: PimSyncEngine, private val journal: SharedJournal, private val engine: PimSyncEngine,
    private val identity: SharedIdentity, private val force: Boolean = false, private val calendarKey: (CalendarDef) -> ByteArray? = { null }
) {
    private val owner = identity.owner
    private val objects: Map<String, ObjectInspection> = personal.inspectAll().associateBy { it.objectId }
    private val known: MutableSet<String> = objects.values.flatMapTo(HashSet()) { inspection -> inspection.history.map { it.operationId } }
    private val identitySources = sources(objects[SharedIds.IDENTITY])
    /** Modifications de proches ramenées dans Personnel. */
    var imported = 0
        private set
    /** Objets laissés de côté parce que cet appareil est en retard. */
    var waiting = 0
        private set

    /** Passage d'une forme à l'autre, pour un type d'objet. */
    private interface Form {
        fun project(operation: Operation, history: List<Operation>): String
        fun same(a: String, b: String): Boolean
        fun merge(personal: Operation?, history: List<Operation>, received: Operation): String
        /** Faux : modification reçue inutilisable, à remplacer par la version du propriétaire. */
        fun readable(received: String): Boolean = true
        /** Rien à publier : même contenu et mêmes droits. */
        fun published(wanted: String, current: String): Boolean = same(wanted, current)
        fun restrict(payload: String): String = payload
    }

    private fun contact(notes: Boolean, readOnly: Boolean) = object : Form {
        override fun project(operation: Operation, history: List<Operation>) =
            restrict(VCardCodec.encode(SharedContact.project(ContactPayload.read(operation, history), notes)))
        override fun same(a: String, b: String) = a == b || ContactPayload.same(VCardCodec.decode(a), VCardCodec.decode(b))
        override fun merge(personal: Operation?, history: List<Operation>, received: Operation) = VCardCodec.encode(
            SharedContact.merge(personal?.let { ContactPayload.read(it, history) }, VCardCodec.decode(received.payload.orEmpty()), notes))
        override fun published(wanted: String, current: String) = SharedContact.isReadOnly(wanted) == SharedContact.isReadOnly(current) && same(wanted, current)
        override fun restrict(payload: String) = SharedContact.restrict(payload, readOnly)
    }

    /** [key] : clé de l'agenda s'il est protégé ; rien n'en sort alors en clair, même un événement pas encore chiffré dans Personnel. */
    private fun events(calendarId: String, key: ByteArray?) = object : Form {
        override fun project(operation: Operation, history: List<Operation>): String {
            val payload = operation.payload.orEmpty()
            if (key == null) return SharedEvent.project(payload, operation.createdAtMillis)
            val clear = checkNotNull(EventPayload.decryptToClear(payload, key)) { "Événement chiffré avec un autre mot de passe" }
            return SharedEvent.seal(SharedEvent.project(clear, operation.createdAtMillis), key)
        }
        override fun same(a: String, b: String): Boolean {
            if (key == null) return SharedEvent.same(a, b)
            return SharedEvent.same(SharedEvent.open(a, key) ?: return false, SharedEvent.open(b, key) ?: return false)
        }
        override fun merge(personal: Operation?, history: List<Operation>, received: Operation) =
            SharedEvent.toPersonal(SharedEvent.open(received.payload.orEmpty(), key).orEmpty(), calendarId, received.createdAtMillis, key)
        override fun readable(received: String) = SharedEvent.open(received, key)?.let { runCatching { ICalendarCodec.decodeOne(it) }.isSuccess } == true
    }

    /** D'abord les contacts, avec l'ancien mot de passe : la fiche de la personne, qui peut le changer, passe en dernier. */
    fun contacts() {
        val shared = objects.values.filter { it.objectId.startsWith(SharedIds.SHARE) && PimSyncObjects.isContact(it.objectId.removePrefix(SharedIds.SHARE)) }
        for (mark in shared) {
            val personalId = mark.objectId.removePrefix(SharedIds.SHARE)
            val settings = ShareMark.of(mark)
            exchange(personalId, SharedIds.contact(owner, personalId), settings.shared, listOf(mark), contact(settings.notes ?: identity.notes, settings.editable == false))
        }
        member()
        retire(SharedIds.CONTACT)
    }

    fun member() = publish(SharedIds.member(owner), SharedMember.encode(identity), identitySources) { a, b -> a == b }

    fun hasMember() = SharedHeads.shown(journal.history(SharedIds.member(owner))) != null

    fun calendars() {
        val marks = objects.values.filter { it.objectId.startsWith(SharedIds.SHARE + CalendarDefs.PREFIX) }
        for (mark in marks) {
            val personalId = mark.objectId.removePrefix(SharedIds.SHARE)
            val definition = objects[personalId]
            val def = CalendarDefs.current(personalId, definition)
            val settings = ShareMark.of(mark)
            val shared = def != null && settings.covers(def)
            val key = if (shared && def!!.isPrivate) calendarKey(def) else null
            // Mot de passe pas encore saisi ici : un autre appareil s'en charge, rien ne change dans Commun.
            if (key == null && settings.shared && def?.isPrivate == true) continue
            val sharedId = SharedIds.calendar(owner, personalId)
            val form = events(personalId, key)
            val eventIds = LinkedHashMap<String, String>()
            if (shared) objects.values.filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) && calendarsOf(it, encrypted = key != null).contains(personalId) }
                .forEach { eventIds[SharedIds.event(sharedId, it.objectId)] = it.objectId }
            val inside = eventIds.keys.toSet()
            journal.ids(SharedIds.EVENT).filter { SharedIds.calendarOf(it) == sharedId && it !in inside }.forEach { eventIds[it] = SharedIds.personalEvent(it) }
            for ((eventId, personalEvent) in eventIds) {
                // Chiffré avec un ancien mot de passe : laissé tel quel, sans bloquer les autres.
                if (key != null && eventId in inside && CalendarProtection.payloads(objects.getValue(personalEvent)).any { EventPayload.decryptToClear(it, key) == null }) continue
                val created = shared && objects[personalEvent] == null && journal.history(eventId).none(SharedHeads::byOwner)
                exchange(personalEvent, eventId, eventId in inside || created, listOfNotNull(mark, definition), form)
            }
            publish(sharedId, if (shared) SharedCalendar.encode(def!!, settings.lock, key) else null, sources(mark, definition)) { a, b -> SharedCalendar.same(a, b, key) }
        }
        retire(SharedIds.CALENDAR, SharedIds.EVENT)
    }

    /** Agendas cités par les versions actuelles d'un événement ; vide s'il est supprimé ou illisible. */
    private fun calendarsOf(inspection: ObjectInspection, encrypted: Boolean): Set<String> = CalendarProtection.payloads(inspection)
        .filter { encrypted || !EventPayload.isEncrypted(it) }.map(EventPayload::calendarOf).toSet()

    private fun sources(vararg inspections: ObjectInspection?): List<String> =
        inspections.filterNotNull().flatMap { Ancestry.heads(it.history) }.map { it.operationId }

    private fun exchange(personalId: String, sharedId: String, shared: Boolean, conditions: List<ObjectInspection>, form: Form) {
        val history = journal.history(sharedId)
        val owned = history.filter(SharedHeads::byOwner)
        var current = objects[personalId] ?: ObjectInspection(personalId, ObjectState.Missing, emptyList(), emptyList())
        if (isBehind(owned) || (current.state is ObjectState.Missing && owned.isNotEmpty())) { waiting++; return }
        var last: Operation? = null
        val pending = if (shared) Ancestry.heads(history).filterNot(SharedHeads::byOwner) else emptyList()
        for (edit in pending) {
            val state = current.state
            if (state is ObjectState.Deleted) break
            if (edit.kind == OperationKind.UPSERT && !form.readable(edit.payload.orEmpty())) continue
            val operation = (state as? ObjectState.Current)?.operation
            val before = Ancestry.heads(owned.filter { edit.version.strictlyDominates(it.version) })
            val published = SharedHeads.shown(before)?.payload
            val untouched = operation != null && published != null && form.same(form.project(operation, current.history), published)
            val base = current.history.filter { old -> before.any { old.operationId in it.proof!!.sources } }
            // Rien de partagé n'a changé ici depuis : la modification s'ajoute. Sinon les deux se croisent, l'utilisateur choisira.
            val baseVersion = if (operation != null && (untouched || force)) operation.version else VersionVector.joinAll(base.map { it.version })
            last = if (edit.kind == OperationKind.DELETE) personal.deleteFromBase(personalId, baseVersion)
            else if (operation == null || !form.same(form.project(operation, current.history), edit.payload.orEmpty()))
                personal.upsertFromBase(personalId, form.merge(operation ?: base.lastOrNull { it.payload != null }, current.history, edit), baseVersion)
            else continue
            imported++
            current = personal.inspect(personalId)
            current.history.mapTo(known) { it.operationId }
        }
        val state = current.state
        val shown = SharedHeads.shown(history)
        // En conflit, seule la version montrée est citée : la prochaine modification d'un proche ne doit pas effacer l'autre.
        val origin = if (state is ObjectState.Conflict) (if (shown != null && SharedHeads.byOwner(shown)) shown.proof!!.sources else listOfNotNull(last?.operationId))
            else sources(current)
        val from = (identitySources + sources(*conditions.toTypedArray()) + origin).distinct()
        val wanted = when {
            !shared || state is ObjectState.Deleted || state is ObjectState.Missing -> null
            state is ObjectState.Current -> form.project(state.operation, current.history)
            // Conflit à régler : Commun garde ce qu'il montrait, mais la modification reçue est prise en compte.
            pending.isEmpty() -> return
            else -> shown?.payload?.let(form::restrict)
        }
        publish(sharedId, wanted, from, always = pending.isNotEmpty(), form::published)
    }

    private fun isBehind(owned: List<Operation>) = !force && Ancestry.heads(owned).any { head -> head.proof!!.sources.any { it !in known } }

    /** [wanted] nul : ne plus partager. [always] : signer à nouveau, même à l'identique, pour remplacer la version d'un proche. */
    private fun publish(sharedId: String, wanted: String?, sources: List<String>, always: Boolean = false, same: (String, String) -> Boolean) {
        val history = journal.history(sharedId)
        if (wanted == null && history.isEmpty()) return
        if (isBehind(history.filter(SharedHeads::byOwner))) { waiting++; return }
        val heads = Ancestry.heads(history)
        val done = if (wanted == null) heads.all { it.kind == OperationKind.DELETE }
            else heads.isNotEmpty() && heads.all { SharedHeads.byOwner(it) && it.payload != null && same(wanted, it.payload!!) }
        if (done && !always) return
        journal.signing(identity.keys, sources) { if (wanted == null) engine.delete(sharedId) else engine.upsert(sharedId, wanted) }
    }

    /** Retire ce qui a été publié avec une identité abandonnée (voir [SharedIdentity.retired]). */
    private fun retire(vararg prefixes: String) = identity.retired.forEach { keys ->
        val old = SharedKeys.ownerId(keys.publicKey)
        (prefixes.flatMap(journal::ids) + SharedIds.member(old)).filter { SharedIds.ownerOf(it) == old && SharedHeads.shown(journal.history(it)) != null }
            .forEach { id -> journal.signing(keys) { engine.delete(id) } }
    }
}
