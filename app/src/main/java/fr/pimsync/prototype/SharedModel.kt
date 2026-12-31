package fr.pimsync.prototype

import fr.pimsync.engine.Ancestry
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationKind
import fr.pimsync.engine.PimSyncEngine
import org.json.JSONArray
import org.json.JSONObject

/**
 * Noms des objets du partage. Dans Personnel : l'identité de l'utilisateur et ce qu'il a coché. Dans Commun : des objets
 * dont le nom contient leur propriétaire (empreinte de sa clé), et leur agenda pour un événement.
 */
object SharedIds {
    const val IDENTITY = "pimsync-commun-identity"
    const val SHARE = "pimsync-share-"
    const val MEMBER = "pc-member."
    const val CONTACT = "pc-contact."
    const val CALENDAR = "pc-calendar."
    const val EVENT = "pc-event."
    private val PLAIN = Regex("[A-Za-z0-9_-]{1,36}")

    fun member(owner: String) = MEMBER + owner
    fun contact(owner: String, personalId: String) = "$CONTACT$owner." + part(PimSyncObjects.contactPart(personalId))
    fun calendar(owner: String, personalId: String) = "$CALENDAR$owner." + part(personalId.removePrefix(CalendarDefs.PREFIX))
    fun event(calendarId: String, personalId: String) = EVENT + calendarId.removePrefix(CALENDAR) + "." + part(personalId.removePrefix(PimSyncCalendar.EVENT_PREFIX))
    fun newEvent(calendarId: String) = event(calendarId, java.util.UUID.randomUUID().toString())

    /** L'identifiant d'origine, sauf s'il contient un point ou s'il est trop long. */
    private fun part(name: String) = if (PLAIN.matches(name)) name else SharedKeys.hash(name).take(32)

    fun ownerOf(sharedId: String): String = sharedId.split('.').getOrElse(1) { "" }
    fun calendarOf(eventId: String): String = eventId.split('.').let { "$CALENDAR${it.getOrElse(1) { "" }}.${it.getOrElse(2) { "" }}" }
    /** Événement créé par un proche : l'objet personnel que chaque appareil du propriétaire lui donne. */
    fun personalEvent(eventId: String) = PimSyncCalendar.EVENT_PREFIX + eventId.substringAfterLast('.')

    fun isPersonal(objectId: String) = objectId == IDENTITY || objectId.startsWith(SHARE)
}

/**
 * Identité de l'utilisateur, gardée dans Personnel pour que tous ses appareils signent pareil.
 * [retired] : clés abandonnées, quand deux appareils ont créé chacun la leur avant de se synchroniser.
 */
data class SharedIdentity(
    val keys: SharedKeys.Pair, val name: String, val lock: EditLock? = null, val notes: Boolean = false,
    val retired: List<SharedKeys.Pair> = emptyList()
) {
    val owner: String get() = SharedKeys.ownerId(keys.publicKey)

    fun encode(): String = JSONObject().apply {
        put("public", keys.publicKey); put("private", keys.privateKey); put("name", name); put("notes", notes)
        lock?.let { put("lock", it.toJson()) }
        if (retired.isNotEmpty()) put("retired", JSONArray(retired.map { JSONObject().apply { put("public", it.publicKey); put("private", it.privateKey) } }))
    }.toString()

    companion object {
        fun decode(payload: String): SharedIdentity {
            fun keys(json: JSONObject) = SharedKeys.Pair(json.getString("public"), json.getString("private"))
            val json = JSONObject(payload)
            val retired = json.optJSONArray("retired")
            return SharedIdentity(keys(json), json.optString("name"), EditLock.from(json.optJSONObject("lock")), json.optBoolean("notes"),
                (0 until (retired?.length() ?: 0)).map { keys(retired!!.getJSONObject(it)) })
        }

        /** Identité du journal personnel, ou null. Deux identités concurrentes n'en font plus qu'une, la même sur chaque appareil. */
        fun read(personal: PimSyncEngine): SharedIdentity? = when (val state = personal.inspect(SharedIds.IDENTITY).state) {
            is ObjectState.Current -> decode(state.operation.payload.orEmpty())
            is ObjectState.Conflict -> {
                val all = state.concurrentOperations.filter { it.payload != null }.sortedBy { it.operationId }.map { decode(it.payload!!) }
                val main = all.firstOrNull()
                val others = all.flatMap { listOf(it.keys) + it.retired }.filter { it != main?.keys }.distinct().sortedBy { it.publicKey }
                main?.copy(retired = others)?.also { personal.upsert(SharedIds.IDENTITY, it.encode()) }
            }
            else -> null
        }
    }
}

/** Case « Partager » d'un contact ou d'un agenda. [lock] : mot de passe de modification, pour un agenda. */
data class ShareMark(val shared: Boolean, val lock: EditLock? = null) {
    fun encode(): String = JSONObject().apply { put("shared", shared); lock?.let { put("lock", it.toJson()) } }.toString()

    companion object {
        fun id(personalId: String) = SharedIds.SHARE + personalId

        /** Deux appareils en désaccord : on ne partage pas. */
        fun of(inspection: ObjectInspection?): ShareMark {
            val heads = when (val state = inspection?.state) {
                is ObjectState.Current -> listOf(state.operation)
                is ObjectState.Conflict -> state.concurrentOperations
                else -> emptyList()
            }
            val marks = heads.map { head -> runCatching { JSONObject(head.payload.orEmpty()) }.getOrNull()
                ?.let { ShareMark(it.optBoolean("shared"), runCatching { EditLock.from(it.optJSONObject("lock")) }.getOrNull()) } ?: ShareMark(false) }
            return ShareMark(marks.isNotEmpty() && marks.all { it.shared }, marks.firstOrNull()?.lock)
        }
    }
}

/** Ce qu'une personne dit d'elle dans Commun. [lock] : mot de passe pour modifier les contacts qu'elle partage. */
data class SharedMember(val owner: String, val name: String, val lock: EditLock?) {
    companion object {
        fun encode(identity: SharedIdentity): String =
            JSONObject().apply { put("name", identity.name); identity.lock?.let { put("lock", it.toJson()) } }.toString()

        fun decode(owner: String, payload: String): SharedMember = JSONObject(payload)
            .let { SharedMember(owner, it.optString("name").ifBlank { "Sans nom" }, EditLock.from(it.optJSONObject("lock"))) }
    }
}

data class SharedCalendar(val id: String, val name: String, val color: Int, val lock: EditLock?) {
    companion object {
        fun encode(def: CalendarDef, lock: EditLock?): String =
            JSONObject().apply { put("name", def.name); put("color", def.color); lock?.let { put("lock", it.toJson()) } }.toString()

        fun decode(id: String, payload: String): SharedCalendar = JSONObject(payload).let {
            SharedCalendar(id, it.optString("name").ifBlank { "Agenda" }, it.optInt("color", CalendarDefs.DEFAULT_COLOR), EditLock.from(it.optJSONObject("lock")))
        }
    }
}

/** Fiche telle qu'elle part dans Commun, et retour d'une modification faite par un proche. */
object SharedContact {
    /**
     * Ne partent pas : note (sauf choix contraire), libellés, favori, numéro par défaut, messagerie directe, et les
     * données propres à une application (fiche d'appel comprise).
     */
    fun project(card: PimContactCard, notes: Boolean): PimContactCard {
        fun plain(values: List<PimLabeledValue>) = values.map { it.copy(primary = null) }
        return card.copy(
            typedPhones = plain(card.typedPhones), typedEmails = plain(card.typedEmails), notes = if (notes) card.notes else emptyList(),
            categories = emptyList(), starred = null, sendToVoicemail = null, extras = card.extras.filter(::travels).map { it.copy(primary = 0) }
        )
    }

    private fun travels(row: PimExtraRow) = row.mimeType in VCardCodec.FORMAT_2_TYPES && row.blob.isEmpty()

    /** [personal] garde ce qui n'a pas été partagé ; le reste vient de [received]. */
    fun merge(personal: PimContactCard?, received: PimContactCard, notes: Boolean): PimContactCard {
        val card = project(received, notes)
        if (personal == null) return card
        return ContactPayload.fillFlags(card.copy(
            notes = if (notes) card.notes else personal.notes, categories = personal.categories,
            starred = personal.starred, sendToVoicemail = personal.sendToVoicemail,
            extras = personal.extras.filterNot(::travels) + card.extras.map { row ->
                row.copy(primary = personal.extras.firstOrNull { it.mimeType == row.mimeType && it.columns == row.columns }?.primary ?: 0)
            }
        ), personal)
    }
}

/** Événement tel qu'il part dans Commun : iCalendar en clair, sans l'agenda, que le nom de l'objet donne déjà. */
object SharedEvent {
    fun project(payload: String, stampMillis: Long): String = ICalendarCodec.encode(ICalendarCodec.decodeOne(payload), stampMillis)

    fun toPersonal(payload: String, calendarId: String, stampMillis: Long): String =
        EventPayload.wrap(calendarId, ICalendarCodec.decodeOne(payload), null, stampMillis)

    fun same(a: String, b: String): Boolean = content(a) == content(b)

    /** L'heure d'écriture ne fait pas partie du contenu. */
    private fun content(payload: String) = payload.lineSequence().filterNot { it.startsWith("DTSTAMP") }.map { it.trimEnd('\r') }.toList()
}

/** Version à afficher d'un objet de Commun quand plusieurs se croisent : celle du propriétaire, sinon la même partout. */
object SharedHeads {
    private val latest = compareBy<Operation>({ it.version.counters.values.sum() }, { it.operationId })

    fun shown(history: List<Operation>): Operation? {
        val heads = Ancestry.heads(history)
        val owned = heads.filter(::byOwner)
        return (owned.ifEmpty { heads }).maxWithOrNull(latest)?.takeIf { it.kind == OperationKind.UPSERT }
    }

    fun byOwner(operation: Operation): Boolean =
        operation.proof?.let { SharedKeys.ownerId(it.signer) == SharedIds.ownerOf(operation.objectId) } == true
}
