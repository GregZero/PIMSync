package fr.pimsync.prototype

import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationKind
import fr.pimsync.engine.OperationReadResult
import fr.pimsync.engine.OperationStore
import java.util.concurrent.ConcurrentHashMap

/**
 * Journal du dossier Commun, lu une fois. N'en ressort que ce que son auteur avait le droit d'écrire : le propriétaire
 * de l'objet, ou quelqu'un qui a le mot de passe de modification. Le reste est ignoré, sans être effacé.
 */
class SharedJournal(private val files: OperationStore) : OperationStore {
    private val histories = linkedMapOf<String, MutableList<Operation>>()
    /** Fichiers pas encore complets, ou d'une version plus récente : ils n'empêchent pas de lire le reste. */
    val unreadable: Int
    /** Opérations sans signature valable ou sans droit. */
    val refused: Int
    private var signer: SharedKeys.Pair? = null
    private var sources: List<String> = emptyList()

    init {
        val read = files.readAll()
        unreadable = read.invalidRecords.size
        val signed = read.operations.filter(::verified).map(::named).distinctBy { it.operationId }
        val byOwner = signed.filter(SharedHeads::byOwner).groupBy { it.objectId }
        fun <T> current(id: String, read: (String) -> T): T? =
            byOwner[id]?.let(SharedHeads::shown)?.payload?.let { runCatching { read(it) }.getOrNull() }
        val readOnly = HashMap<String, Boolean>()
        val contactLocks = HashMap<String, String?>()
        val calendarLocks = HashMap<String, String?>()
        val allowed = signed.filter { operation ->
            val id = operation.objectId
            val key = operation.proof!!.signer
            when {
                SharedHeads.byOwner(operation) -> true
                // Un proche peut corriger un contact, pas le retirer du partage.
                id.startsWith(SharedIds.CONTACT) -> operation.kind == OperationKind.UPSERT &&
                    !readOnly.getOrPut(id) { current(id, SharedContact::isReadOnly) ?: false } && key ==
                    contactLocks.getOrPut(SharedIds.ownerOf(id)) { val owner = SharedIds.ownerOf(id); current(SharedIds.member(owner)) { SharedMember.decode(owner, it) }?.lock?.publicKey }
                id.startsWith(SharedIds.EVENT) -> key ==
                    calendarLocks.getOrPut(SharedIds.calendarOf(id)) { val calendar = SharedIds.calendarOf(id); current(calendar) { SharedCalendar.decode(calendar, it) }?.lock?.publicKey }
                else -> false
            }
        }
        refused = read.operations.size - allowed.size
        allowed.forEach { histories.getOrPut(it.objectId) { mutableListOf() } += it }
    }

    fun history(objectId: String): List<Operation> = histories[objectId].orEmpty()
    fun ids(prefix: String): List<String> = histories.keys.filter { it.startsWith(prefix) }

    /** Le propriétaire de ce contact l'a mis en lecture seule, même pour ceux qui ont son mot de passe. */
    fun isReadOnly(contactId: String): Boolean =
        SharedHeads.shown(history(contactId).filter(SharedHeads::byOwner))?.payload?.let(SharedContact::isReadOnly) == true

    /** Écrit avec [keys] ce que [action] ajoute. [from] : voir [fr.pimsync.engine.OperationProof.sources]. */
    fun <T> signing(keys: SharedKeys.Pair, from: List<String> = emptyList(), action: () -> T): T {
        signer = keys
        sources = from
        return try { action() } finally { signer = null }
    }

    override fun readAll() = OperationReadResult(histories.values.flatten())

    override fun append(operation: Operation) {
        val signed = SharedKeys.sign(operation, checkNotNull(signer) { "Écriture dans Commun sans signature" }, sources)
        files.append(signed)
        histories.getOrPut(signed.objectId) { mutableListOf() } += named(signed)
    }

    /** Deux personnes ne peuvent pas se gêner en prenant le même identifiant d'opération. */
    private fun named(operation: Operation) =
        operation.copy(operationId = SharedKeys.hash(operation.proof!!.signer + "|" + operation.operationId).take(40))

    companion object {
        /** Une signature vérifiée une fois ne change plus : le calcul ne se refait pas à chaque synchro. */
        private val checked = ConcurrentHashMap<Operation, Boolean>()

        private fun verified(operation: Operation): Boolean = operation.objectId.startsWith("pc-") && operation.proof != null &&
            checked.getOrPut(operation) { SharedKeys.verify(operation) }
    }
}
