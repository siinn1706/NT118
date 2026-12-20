package vn.uit.healthos.core.data.outbox

/** Delay before the outbox retries a run that left retryable items: doubling from 30 s, never above 5 minutes. */
object OutboxBackoff {
    const val BASE_DELAY_MS = 30_000L
    const val MAX_DELAY_MS = 5 * 60_000L
    private const val MAX_SHIFT = 10

    fun delayMs(attempt: Int): Long =
        (BASE_DELAY_MS shl (attempt - 1).coerceIn(0, MAX_SHIFT)).coerceAtMost(MAX_DELAY_MS)
}
