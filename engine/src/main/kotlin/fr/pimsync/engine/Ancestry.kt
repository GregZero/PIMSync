package fr.pimsync.engine

/** Finds the operations a version was built on. */
object Ancestry {
    /** Operations of [history] that [operation] already took into account, from the most recent to the oldest. */
    fun of(operation: Operation, history: List<Operation>): List<Operation> =
        history.filter { operation.version.strictlyDominates(it.version) }.sortedWith(latestFirst)

    /** The operations of [history] that no other one replaces. */
    fun heads(history: List<Operation>): List<Operation> = history.filter { candidate ->
        history.none { other -> other.operationId != candidate.operationId && other.version.strictlyDominates(candidate.version) }
    }.sortedWith(compareBy<Operation>({ it.deviceId }, { it.operationId }))

    /** The latest operation known to every one of [heads]: the common starting point of a conflict, if there is one. */
    fun common(heads: List<Operation>, history: List<Operation>): Operation? {
        val shared = history.filter { candidate -> heads.all { it.version.strictlyDominates(candidate.version) } }
        val latest = shared.filter { candidate -> shared.none { it.version.strictlyDominates(candidate.version) } }
        return latest.singleOrNull()
    }

    // The sum of the counters grows along every causal chain, so an operation always comes before its ancestors.
    private val latestFirst = compareByDescending<Operation> { it.version.counters.values.sum() }.thenBy { it.operationId }
}
