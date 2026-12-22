package vn.uit.healthos.core.data.outbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult

/**
 * A feature's sender for one outbox `type`. Register it with
 * `@Binds @IntoMap @StringKey("<type>")` in the feature's Hilt module.
 */
fun interface OutboxHandler {
    suspend fun send(payloadJson: String): ApiResult<Unit>

    /**
     * Called once when the outbox gives up on an item it could not deliver (a permanent error, or too many retryable
     * failures), so the feature can show the failure instead of waiting forever.
     */
    suspend fun onDropped(payloadJson: String) = Unit
}

enum class OutboxRunResult {
    /** Nothing left that can be sent now. */
    SUCCESS,

    /** A transient failure: run again later with backoff. */
    RETRY,

    /** Items wait for a session (signed out, expired, or refused with 401/403); run again after the next sign-in. */
    HELD,
}

/**
 * Sends pending items oldest first.
 * - Retryable failures stay queued and ask for a retry; 5xx counts an attempt, while network failures and 429 do not.
 * - Session failures never drop or count against an item: with no signed-in account nothing is sent, a 401 stops the
 *   run (every later request would fail the same way), and a 403 holds that item until the next run. Held items wait
 *   for the next sign-in ([OutboxRepository.scheduleSync]) instead of spinning the worker.
 * - Items queued by another account are skipped until that account signs in again.
 * - Items past their TTL (see [OutboxRetention.isExpired]) are dropped instead of delivering a stale alert.
 * - Permanent failures (other 4xx, unknown type, too many attempts) are dropped so one bad item cannot block the queue;
 *   the handler hears about it through [OutboxHandler.onDropped].
 */
class OutboxProcessor(
    private val store: OutboxStore,
    private val handlers: Map<String, OutboxHandler>,
    private val sessionUserId: () -> String?,
    private val maxAttempts: Int = 20,
    private val batchSize: Int = 50,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    private enum class Outcome { DONE, RETRY, HELD, STOP }

    suspend fun run(): OutboxRunResult {
        var needsRetry = false
        var held = false
        var cursor = 0L
        while (true) {
            val batch = store.pending(afterId = cursor, limit = batchSize)
            if (batch.isEmpty()) break
            for (item in batch) {
                // A cancelled run (scheduleSync() replacing a delayed retry, WorkManager's time limit, lost network)
                // stops between items. Each item is sent and recorded without interruption: cancelling a request the
                // server already took would leave its item queued to be sent again.
                currentCoroutineContext().ensureActive()
                cursor = item.id
                when (withContext(NonCancellable) { process(item) }) {
                    Outcome.DONE -> Unit
                    Outcome.RETRY -> needsRetry = true
                    Outcome.HELD -> held = true
                    Outcome.STOP -> return if (sessionUserId() == null) OutboxRunResult.HELD else OutboxRunResult.RETRY
                }
            }
        }
        return when {
            needsRetry -> OutboxRunResult.RETRY
            held -> OutboxRunResult.HELD
            else -> OutboxRunResult.SUCCESS
        }
    }

    private suspend fun process(item: OutboxEntity): Outcome {
        if (OutboxRetention.isExpired(item.type, item.createdAt, nowMs())) {
            log("Dropping expired outbox item ${item.id} (${item.type})")
            store.delete(item.id)
            handlers[item.type]?.let { notifyDropped(item, it) }
            return Outcome.DONE
        }
        val userId = sessionUserId() ?: return Outcome.STOP
        if (item.ownerUserId != null && item.ownerUserId != userId) return Outcome.HELD
        val handler = handlers[item.type]
        if (handler == null) {
            log("Dropping outbox item ${item.id}: no handler for type ${item.type}")
            store.delete(item.id)
            return Outcome.DONE
        }
        // An unexpected exception is a bug or a transient fault, never a server verdict: keep the item.
        var crashed = false
        val result = try {
            handler.send(item.payloadJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            crashed = true
            ApiResult.Failure(ApiError(ApiError.UNKNOWN, e.message ?: e.javaClass.simpleName))
        }
        return when (result) {
            is ApiResult.Success -> {
                store.delete(item.id)
                Outcome.DONE
            }
            is ApiResult.Failure -> onFailure(item, handler, result.error, crashed)
        }
    }

    private suspend fun onFailure(item: OutboxEntity, handler: OutboxHandler, error: ApiError, crashed: Boolean): Outcome {
        val reason = "${error.code}: ${error.message}"
        when (error.httpStatus) {
            HTTP_UNAUTHORIZED -> {
                store.markHeld(item.id, reason)
                return Outcome.STOP
            }
            HTTP_FORBIDDEN -> {
                store.markHeld(item.id, reason)
                return Outcome.HELD
            }
        }
        // Offline or rate limited says nothing about the item itself: keep it without spending an attempt, so a long
        // outage cannot exhaust the limit and drop data that was never refused.
        if (!crashed && (error.isNetwork || error.httpStatus == HTTP_TOO_MANY_REQUESTS)) {
            store.markHeld(item.id, reason)
            return Outcome.RETRY
        }
        val retryable = crashed || error.isRetryable
        return if (!retryable || item.attempts + 1 >= maxAttempts) {
            log("Dropping outbox item ${item.id} (${item.type}): $reason")
            store.delete(item.id)
            notifyDropped(item, handler)
            Outcome.DONE
        } else {
            store.markFailed(item.id, reason)
            Outcome.RETRY
        }
    }

    private suspend fun notifyDropped(item: OutboxEntity, handler: OutboxHandler) {
        try {
            handler.onDropped(item.payloadJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Outbox drop callback failed for item ${item.id}: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_TOO_MANY_REQUESTS = 429
    }
}
