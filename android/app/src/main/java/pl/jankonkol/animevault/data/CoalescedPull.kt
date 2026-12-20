package pl.jankonkol.animevault.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CoalescedPull<T>(
    private val scope: CoroutineScope,
    private val elapsedMs: () -> Long,
) {
    private val lock = Mutex()
    private var inFlight: Deferred<T>? = null
    private var lastStarted: Long? = null

    suspend fun run(minIntervalMs: Long = 0, pull: suspend () -> T): T? {
        val current = lock.withLock {
            inFlight?.takeUnless { it.isCompleted }?.let { return@withLock it }
            val now = elapsedMs()
            if (lastStarted?.let { now - it < minIntervalMs } == true) return@withLock null
            lastStarted = now
            scope.async { pull() }.also { inFlight = it }
        }
        // Losing a foreground observer leaves the shared pull running for other callers.
        return current?.await()
    }
}
