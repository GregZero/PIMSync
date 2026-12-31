package fr.pimsync.engine

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * One writer at a time inside the app: an automatic synchronisation and a screen that both read the journal and then
 * write to it could otherwise give two operations of this device the same version. Reentrant.
 */
object JournalLock {
    private val lock = ReentrantLock(true)

    fun <T> write(action: () -> T): T = lock.withLock(action)
}
