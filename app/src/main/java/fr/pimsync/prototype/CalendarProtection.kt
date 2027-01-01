package fr.pimsync.prototype

import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine

/** Mot de passe posé sur un agenda existant, ou retiré : écritures au journal, sans dépendance à l'écran ni à Android. */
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
     * Déjà partagé avec les proches, l'agenda le reste, chiffré : ils devront saisir ce mot de passe.
     */
    fun protect(engine: PimSyncEngine, def: CalendarDef, secret: String, saveKey: (ByteArray) -> Unit): Int {
        val all = engine.inspectAll()
        checkNoConflict(all, def.objectId)
        val mark = ShareMark.of(all.firstOrNull { it.objectId == ShareMark.id(def.objectId) })
        check(!mark.shared || secret.length >= SharedKeys.MIN_PASSWORD) {
            "cet agenda est partagé avec tes proches, son mot de passe doit avoir au moins ${SharedKeys.MIN_PASSWORD} caractères."
        }
        // Sinon ils resteraient chiffrés avec l'ancien mot de passe, que plus aucun téléphone ne garderait.
        check(encryptedEvents(all, def.objectId).isEmpty()) {
            "des événements sont encore chiffrés avec l’ancien mot de passe. Termine d’abord son retrait."
        }
        val (secured, key) = withPassword(def, secret)
        // La clé d'abord : si la suite échoue, l'agenda ne se retrouve pas privé sans clé sur ce téléphone.
        saveKey(key)
        engine.upsert(def.objectId, CalendarDefs.encode(secured))
        // Un seul mot de passe : celui de l'agenda remplace l'ancien mot de passe de modification.
        if (mark.covers(def)) engine.upsert(ShareMark.id(def.objectId), ShareMark(true, mark.lock?.let { SharedKeys.lockWith(key) }, protected = true).encode())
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

    /** [unreadable] : événements que la clé n'ouvre pas, laissés tels quels. */
    data class Removal(val decrypted: Int, val unreadable: Int)

    /**
     * Retire le mot de passe : les événements sont réécrits en clair, puis l'agenda cesse d'être privé.
     * Interrompu en route, l'agenda reste privé et on peut recommencer. Sert aussi à finir un retrait, quand un autre
     * téléphone a encore envoyé un événement chiffré. Partagé avec les proches, l'agenda ne l'est plus : le contenu
     * protégé ne leur parvient en clair que si l'utilisateur coche à nouveau.
     */
    fun unprotect(engine: PimSyncEngine, def: CalendarDef, key: ByteArray): Removal {
        val all = engine.inspectAll()
        checkNoConflict(all, def.objectId)
        if (def.isPrivate && ShareMark.of(all.firstOrNull { it.objectId == ShareMark.id(def.objectId) }).shared)
            engine.upsert(ShareMark.id(def.objectId), ShareMark(false).encode())
        val encrypted = encryptedEvents(all, def.objectId)
        val clear = encrypted.mapNotNull { (id, payload) -> EventPayload.decryptToClear(payload, key)?.let { id to it } }
        clear.forEach { (id, payload) -> engine.upsert(id, payload) }
        if (def.isPrivate) engine.upsert(def.objectId, CalendarDefs.encode(def.copy(salt = "", check = "")))
        return Removal(clear.size, encrypted.size - clear.size)
    }

    fun clearEvents(all: List<ObjectInspection>, defId: String) = events(all, defId, encrypted = false)

    fun encryptedEvents(all: List<ObjectInspection>, defId: String) = events(all, defId, encrypted = true)

    private fun events(all: List<ObjectInspection>, defId: String, encrypted: Boolean): Map<String, String> = all
        .filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) && it.state is ObjectState.Current }
        .mapNotNull { inspection -> payloads(inspection).firstOrNull()?.let { inspection.objectId to it } }
        .filter { (_, payload) -> EventPayload.isEncrypted(payload) == encrypted && EventPayload.calendarOf(payload) == defId }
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
