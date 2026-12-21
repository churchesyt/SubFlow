package subflow.translation

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class GeminiRateLimiter internal constructor(
    private val now: () -> Long,
    private val wait: suspend (Long) -> Unit
) {
    constructor() : this({ System.nanoTime() / 1_000_000 }, { delay(it) })

    private val lock = Mutex()
    private var previousStart: Long? = null
    private var blockedUntil: Long? = null

    internal suspend fun <T> request(rpm: Int, block: suspend () -> T): T = lock.withLock {
        val nowMs = now()
        val interval = (60_000L + rpm - 1) / rpm
        val cooldown = (blockedUntil?.minus(nowMs) ?: 0L).coerceAtLeast(0)
        if (cooldown > MAX_INLINE_WAIT_MS) {
            throw TranslationUnavailable("El proveedor pidió esperar ${(cooldown + 999) / 1_000} s", 429)
        }
        val spacing = previousStart?.let { interval - (nowMs - it) } ?: 0L
        val waitMs = maxOf(cooldown, spacing)
        if (waitMs > 0) wait(waitMs)
        previousStart = now()
        block()
    }

    /** Called by the request holding the lock, before another request may start. */
    internal fun deferNext(milliseconds: Long) {
        val deadline = now() + milliseconds.coerceAtMost(Long.MAX_VALUE / 4)
        blockedUntil = maxOf(blockedUntil ?: deadline, deadline)
    }
}

internal const val MAX_INLINE_WAIT_MS = 60_000L
