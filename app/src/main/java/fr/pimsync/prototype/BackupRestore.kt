package fr.pimsync.prototype

import fr.pimsync.engine.ConflictHeads
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.Operation
import fr.pimsync.engine.PimSyncEngine
import fr.pimsync.engine.VersionVector

/**
 * Ce qu'une restauration écrit au journal. Elle ajoute de nouvelles opérations de cet appareil et n'efface rien :
 * ni une opération existante, ni un élément créé depuis la sauvegarde.
 */
object BackupRestore {
    data class Write(val objectId: String, val payload: String, val base: VersionVector)

    /** [locked] : événements laissés de côté, il manque une clé pour les ouvrir ou pour les chiffrer comme leur agenda. */
    data class Plan(val writes: List<Write>, val conflicts: Int, val locked: Int)

    /**
     * Toujours : ce qui manque au journal actuel. Avec [includeChanged] : aussi ce qui a été supprimé ou modifié depuis.
     * [keysFor] : clés connues d'un agenda (téléphone, archive) ; seule celle qui correspond est utilisée.
     * Un élément en conflit est laissé à l'utilisateur ; un agenda encore présent garde son nom, sa couleur et son mot de passe.
     */
    fun plan(
        live: List<ObjectInspection>,
        backup: List<ObjectInspection>,
        includeChanged: Boolean,
        keysFor: (String) -> List<ByteArray>
    ): Plan {
        val current = live.associate { it.objectId to it.state }
        val liveDefs = defs(live)
        val savedDefs = defs(backup)
        fun key(def: CalendarDef) = keysFor(def.objectId).firstOrNull { CalendarCrypto.matches(it, def.check) }
        val writes = mutableListOf<Write>()
        var conflicts = 0
        var locked = 0
        // Les agendas d'abord, pour que leurs événements aient où aller.
        val candidates = backup.filter { SharedIds.isPersonal(it.objectId) || PimSyncObjects.isSynced(it.objectId) || it.objectId.startsWith(CalendarDefs.PREFIX) }
            .sortedBy { if (it.objectId.startsWith(CalendarDefs.PREFIX)) 0 else 1 }
        for (saved in candidates) {
            val heads = heads(saved.state)
            var payload = ConflictHeads.preferredForDisplay(heads, "")?.payload ?: continue
            val state = current[saved.objectId]
            // Partage : seulement s'il n'en reste rien. Une restauration ne repartage pas ce qui a été retiré depuis, et ne change pas les clés.
            if (SharedIds.isPersonal(saved.objectId) && state != null && state != ObjectState.Missing) continue
            when (state) {
                null, ObjectState.Missing -> Unit
                is ObjectState.Conflict -> { if (includeChanged) conflicts++; continue }
                is ObjectState.Deleted -> if (!includeChanged) continue
                is ObjectState.Current ->
                    if (!includeChanged || state.operation.payload == payload || saved.objectId.startsWith(CalendarDefs.PREFIX)) continue
            }
            if (saved.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX)) {
                val calendar = EventPayload.calendarOf(payload)
                val before = savedDefs[calendar]
                val after = liveDefs[calendar] ?: before
                val encrypted = EventPayload.isEncrypted(payload)
                // Le mot de passe de l'agenda a pu être ajouté, retiré ou changé depuis : l'événement suit l'état actuel.
                if (after != null && (if (encrypted) after.salt != before?.salt else after.isPrivate)) {
                    val clear = if (encrypted) before?.let(::key)?.let { EventPayload.decryptToClear(payload, it) } else payload
                    val newKey = if (after.isPrivate) key(after) else null
                    if (clear == null || (after.isPrivate && newKey == null)) { locked++; continue }
                    // Même contenu qu'aujourd'hui, seul le chiffrement a changé : rien à réécrire.
                    val now = (state as? ObjectState.Current)?.operation?.payload
                    if (now != null && EventPayload.unwrap(now) { newKey } == EventPayload.unwrap(clear) { null }) continue
                    payload = if (newKey != null) EventPayload.encryptClear(clear, newKey) else clear
                }
            }
            // La nouvelle version suit à la fois l'état actuel et la sauvegarde : pas de faux conflit avec un appareil qui a encore l'original.
            val base = VersionVector.joinAll((heads(state) + heads).map { it.version })
            writes += Write(saved.objectId, payload, base)
        }
        return Plan(writes, conflicts, locked)
    }

    fun apply(engine: PimSyncEngine, plan: Plan) = plan.writes.forEach { engine.upsertFromBase(it.objectId, it.payload, it.base) }

    /** Contacts d'un autre compte à copier : ni déjà dans PIMSync, ni en double entre deux comptes (Google et WhatsApp…). */
    fun newContacts(existing: List<PimContactCard>, candidates: List<PimContactCard>): List<PimContactCard> {
        val known = existing.groupByTo(mutableMapOf(), ::nameKey)
        return candidates.filter { card ->
            val sameName = known.getOrPut(nameKey(card)) { mutableListOf() }
            sameName.none { samePerson(it, card) }.also { if (it) sameName += card }
        }
    }

    private fun nameKey(card: PimContactCard) = card.displayName.trim().lowercase().replace(Regex("\\s+"), " ")

    /** À nom égal : un numéro ou une adresse en commun, ou rien d'autre que le nom à ajouter. */
    private fun samePerson(known: PimContactCard, card: PimContactCard): Boolean {
        val reach = reach(card)
        return reach.isEmpty() || reach.any(reach(known)::contains)
    }

    /** 06 12…, +33 6 12… et 0033 6 12… désignent le même numéro : on compare les 9 derniers chiffres. */
    private fun reach(card: PimContactCard): Set<String> =
        (card.phones.map { it.filter(Char::isDigit).takeLast(9) } + card.emails.map { it.trim().lowercase() }).filter { it.isNotEmpty() }.toSet()

    /** Clés sauvegardées utiles ici : l'agenda existe, est privé, la clé est la bonne et ce téléphone ne l'a pas déjà. */
    fun usableKeys(live: List<ObjectInspection>, saved: Map<String, String>, hasKey: (CalendarDef) -> Boolean): Map<String, ByteArray> =
        live.mapNotNull { inspection ->
            val text = saved[inspection.objectId] ?: return@mapNotNull null
            val payload = (inspection.state as? ObjectState.Current)?.operation?.payload ?: return@mapNotNull null
            val key = runCatching { CalendarCrypto.keyFromText(text) }.getOrNull() ?: return@mapNotNull null
            val def = runCatching { CalendarDefs.decode(inspection.objectId, payload) }.getOrNull() ?: return@mapNotNull null
            if (def.isPrivate && !hasKey(def) && CalendarCrypto.matches(key, def.check)) def.objectId to key else null
        }.toMap()

    private fun defs(all: List<ObjectInspection>): Map<String, CalendarDef> =
        all.filter { it.objectId.startsWith(CalendarDefs.PREFIX) && it.state !is ObjectState.Deleted }.mapNotNull { inspection ->
            ConflictHeads.preferredForDisplay(heads(inspection.state), "")?.payload
                ?.let { runCatching { CalendarDefs.decode(inspection.objectId, it) }.getOrNull() }
        }.associateBy { it.objectId }

    private fun heads(state: ObjectState?): List<Operation> = when (state) {
        is ObjectState.Current -> listOf(state.operation)
        is ObjectState.Deleted -> listOf(state.tombstone)
        is ObjectState.Conflict -> state.concurrentOperations
        ObjectState.Missing, null -> emptyList()
    }
}
