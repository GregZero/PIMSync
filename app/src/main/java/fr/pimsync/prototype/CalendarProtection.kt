package fr.pimsync.prototype

import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine

/** Mot de passe posé sur un agenda existant : écritures au journal, sans dépendance à l'écran ni à Android. */
object CalendarProtection {
    /** Agenda avec un sel et un témoin, et la clé à garder sur ce téléphone. */
    fun withPassword(def: CalendarDef, secret: String): Pair<CalendarDef, ByteArray> {
        val salt = CalendarCrypto.newSalt()
        val key = CalendarCrypto.deriveKey(secret, salt)
        return def.copy(salt = salt, check = CalendarCrypto.checkValue(key)) to key
    }

    /**
     * Rend l'agenda privé puis réécrit ses événements chiffrés ; renvoie leur nombre. Tous les contrôles passent
     * avant la première écriture. Interrompu en route, il se termine avec [encryptEvents].
     */
    fun protect(engine: PimSyncEngine, def: CalendarDef, secret: String, saveKey: (ByteArray) -> Unit): Int {
        checkNoConflict(engine.inspectAll(), def.objectId)
        val (secured, key) = withPassword(def, secret)
        // La clé d'abord : si la suite échoue, l'agenda ne se retrouve pas privé sans clé sur ce téléphone.
        saveKey(key)
        engine.upsert(def.objectId, CalendarDefs.encode(secured))
        return encryptEvents(engine, def.objectId, key)
    }

    /** Chiffre les événements dont la version actuelle est encore en clair ; renvoie leur nombre. */
    fun encryptEvents(engine: PimSyncEngine, defId: String, key: ByteArray): Int {
        val all = engine.inspectAll()
        checkNoConflict(all, defId)
        val events = clearEvents(all, defId)
        events.forEach { (id, payload) -> engine.upsert(id, EventPayload.encryptClear(payload, key)) }
        return events.size
    }

    fun clearEvents(all: List<ObjectInspection>, defId: String): Map<String, String> = all
        .filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) && it.state is ObjectState.Current }
        .mapNotNull { inspection -> payloads(inspection).firstOrNull()?.let { inspection.objectId to it } }
        .filter { (_, payload) -> !EventPayload.isEncrypted(payload) && EventPayload.calendarOf(payload) == defId }
        .toMap()

    fun payloads(inspection: ObjectInspection): List<String> = when (val state = inspection.state) {
        is ObjectState.Current -> listOfNotNull(state.operation.payload)
        is ObjectState.Conflict -> state.concurrentOperations.mapNotNull { it.payload }
        else -> emptyList()
    }

    private fun checkNoConflict(all: List<ObjectInspection>, defId: String) {
        check(all.none { it.state is ObjectState.Conflict && it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) &&
            payloads(it).any { payload -> EventPayload.calendarOf(payload) == defId } }) {
            "cet agenda a des conflits à régler d’abord (onglet Agenda)."
        }
    }
}
