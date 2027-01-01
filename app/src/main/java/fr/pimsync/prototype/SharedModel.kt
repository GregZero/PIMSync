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

/**
 * Case « Partager » d'un contact ou d'un agenda. [lock] : mot de passe de modification, pour un agenda.
 * [protected] : l'agenda avait un mot de passe quand la case a été cochée. S'il ne l'a plus, la case ne vaut plus :
 * un contenu protégé ne doit jamais partir en clair sans un nouvel accord.
 * [editable], [notes] : réglages d'un contact. Null (case cochée avant la 0.4.65) : ceux de [SharedIdentity] s'appliquent.
 */
data class ShareMark(
    val shared: Boolean, val lock: EditLock? = null, val protected: Boolean = false, val editable: Boolean? = null, val notes: Boolean? = null
) {
    fun encode(): String = JSONObject().apply {
        put("shared", shared)
        lock?.let { put("lock", it.toJson()) }
        if (protected) put("protected", true)
        editable?.let { put("editable", it) }
        notes?.let { put("notes", it) }
    }.toString()

    /** Partage valable pour l'état actuel de l'agenda. */
    fun covers(def: CalendarDef): Boolean = shared && protected == def.isPrivate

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
                ?.let { ShareMark(it.optBoolean("shared"), runCatching { EditLock.from(it.optJSONObject("lock")) }.getOrNull(), it.optBoolean("protected"),
                    if (it.has("editable")) it.optBoolean("editable") else null, if (it.has("notes")) it.optBoolean("notes") else null) } ?: ShareMark(false) }
            // Deux appareils en désaccord : le réglage le plus prudent.
            fun both(values: List<Boolean?>) = if (false in values) false else values.firstOrNull()
            val agreed = marks.isNotEmpty() && marks.all { it.shared } && marks.map { it.protected }.distinct().size == 1
            return ShareMark(agreed, marks.firstOrNull()?.lock, marks.firstOrNull()?.protected == true,
                both(marks.map { it.editable }), both(marks.map { it.notes }))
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

/**
 * Agenda dans Commun. Protégé, il ne montre que son existence : nom et couleur sont chiffrés dans [secret], comme ses
 * événements, avec la clé tirée de son mot de passe ([salt], [check] : voir [CalendarDef]).
 */
data class SharedCalendar(
    val id: String, val name: String, val color: Int, val lock: EditLock?,
    val salt: String = "", val check: String = "", val secret: String = ""
) {
    val isPrivate: Boolean get() = salt.isNotEmpty()

    fun accepts(key: ByteArray): Boolean = isPrivate && CalendarCrypto.matches(key, check)

    /** L'agenda avec son vrai nom, ou null si la clé n'est pas la bonne. */
    fun open(key: ByteArray): SharedCalendar? = if (!accepts(key)) null else runCatching {
        val hidden = JSONObject(CalendarCrypto.decrypt(key, secret))
        copy(name = hidden.optString("name").ifBlank { "Agenda" }, color = hidden.optInt("color", CalendarDefs.DEFAULT_COLOR))
    }.getOrNull()

    companion object {
        /** Affiché tant que le mot de passe n'est pas saisi, et par les versions qui ne savent pas le demander. */
        const val HIDDEN_NAME = "Agenda protégé"

        /** [key] : clé de l'agenda s'il est protégé. Un verrou de l'autre sorte (mot de passe ajouté ou retiré depuis) ne part pas. */
        fun encode(def: CalendarDef, lock: EditLock?, key: ByteArray? = null): String = JSONObject().apply {
            if (def.isPrivate) {
                val hidden = JSONObject().put("name", def.name).put("color", def.color).toString()
                put("name", HIDDEN_NAME); put("salt", def.salt); put("check", def.check)
                put("secret", CalendarCrypto.encrypt(checkNotNull(key) { "Agenda protégé sans sa clé" }, hidden))
            } else { put("name", def.name); put("color", def.color) }
            lock?.takeIf { it.usesReadKey == def.isPrivate }?.let { put("lock", it.toJson()) }
        }.toString()

        fun decode(id: String, payload: String): SharedCalendar = JSONObject(payload).let {
            SharedCalendar(id, it.optString("name").ifBlank { "Agenda" }, it.optInt("color", CalendarDefs.DEFAULT_COLOR), EditLock.from(it.optJSONObject("lock")),
                it.optString("salt"), it.optString("check"), it.optString("secret"))
        }

        /** Chiffrer deux fois le même nom donne deux textes différents : un agenda protégé se compare une fois ouvert. */
        fun same(a: String, b: String, key: ByteArray?): Boolean {
            if (a == b) return true
            if (key == null) return false
            fun opened(payload: String) = runCatching { decode("", payload).open(key)?.copy(secret = "") }.getOrNull()
            return opened(a)?.let { it == opened(b) } == true
        }
    }
}

/** Fiche telle qu'elle part dans Commun, et retour d'une modification faite par un proche. */
object SharedContact {
    private const val READ_ONLY = "X-PIMSYNC-READONLY:1"

    /** Ligne ajoutée par le propriétaire : même avec son mot de passe, ce contact ne se modifie pas. */
    fun restrict(payload: String, readOnly: Boolean): String =
        if (!readOnly || isReadOnly(payload)) payload else payload.replaceFirst("END:VCARD", "$READ_ONLY\r\nEND:VCARD")

    fun isReadOnly(payload: String): Boolean = payload.lineSequence().any { it.trimEnd('\r') == READ_ONLY }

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

/** Événement tel qu'il part dans Commun : iCalendar, sans l'agenda, que le nom de l'objet donne déjà. Chiffré si l'agenda est protégé. */
object SharedEvent {
    private const val SEALED = "PIMSYNC-COMMUN-ENC1:"

    fun seal(clear: String, key: ByteArray): String = SEALED + CalendarCrypto.encrypt(key, clear)

    /** iCalendar en clair. Null si la clé manque ou est fausse, ou si un agenda protégé contient un événement en clair. */
    fun open(payload: String, key: ByteArray?): String? = when {
        payload.startsWith(SEALED) != (key != null) -> null
        key == null -> payload
        else -> runCatching { CalendarCrypto.decrypt(key, payload.removePrefix(SEALED)) }.getOrNull()
    }

    fun project(payload: String, stampMillis: Long): String = ICalendarCodec.encode(ICalendarCodec.decodeOne(payload), stampMillis)

    fun toPersonal(payload: String, calendarId: String, stampMillis: Long, key: ByteArray? = null): String =
        EventPayload.wrap(calendarId, ICalendarCodec.decodeOne(payload), null, stampMillis)
            .let { clear -> if (key == null) clear else EventPayload.encryptClear(clear, key, same = true) }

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
