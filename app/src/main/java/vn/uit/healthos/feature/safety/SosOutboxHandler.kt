package vn.uit.healthos.feature.safety

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.outbox.OutboxHandler
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.apiCall
import javax.inject.Inject
import javax.inject.Singleton

const val OUTBOX_TYPE_SOS_EMAIL = "sos.email"

/**
 * Delivers queued SOS alert emails (`POST /v1/emergency/sos`). The endpoint may not be deployed yet, so a 404 is
 * reported as retryable: the alert stays queued (bounded by the outbox attempt limit) instead of being dropped.
 */
@Singleton
class SosOutboxHandler internal constructor(
    private val sosApi: SosApi,
    private val json: Json,
    private val onDeliveryReported: (String, SosEmailDelivery) -> Unit,
) : OutboxHandler {

    @Inject
    constructor(
        sosApi: SosApi,
        store: SosEventStore,
        json: Json,
    ) : this(
        sosApi = sosApi,
        json = json,
        onDeliveryReported = { eventId, delivery ->
            store.update { SosEvents.recordEmailDelivery(it, eventId, delivery) }
        },
    )

    override suspend fun send(payloadJson: String): ApiResult<Unit> {
        val body = try {
            decode(payloadJson)
        } catch (e: SerializationException) {
            return ApiResult.Failure(ApiError(ApiError.PARSE, e.message ?: "Invalid SOS payload"))
        } catch (e: IllegalArgumentException) {
            return ApiResult.Failure(ApiError(ApiError.PARSE, e.message ?: "Invalid SOS payload"))
        }
        return when (val result = apiCall(json) { sosApi.sendSosEmail(body).data }) {
            is ApiResult.Success -> {
                onDeliveryReported(body.clientEventId, sosEmailDeliveryOf(result.data.delivery))
                ApiResult.Success(Unit)
            }
            is ApiResult.Failure -> ApiResult.Failure(retryWhileEndpointMissing(result.error))
        }
    }

    /**
     * The outbox gave up on this alert (expired or permanently refused), so no email will go out: mark the event's
     * email as undelivered instead of leaving the countdown screen showing it as pending. An unreadable payload has no
     * event to update.
     */
    override suspend fun onDropped(payloadJson: String) {
        val body = try {
            decode(payloadJson)
        } catch (e: SerializationException) {
            return
        } catch (e: IllegalArgumentException) {
            return
        }
        onDeliveryReported(body.clientEventId, SosEmailDelivery.UNAVAILABLE)
    }

    private fun decode(payloadJson: String): SosEmailRequestBody =
        json.decodeFromString(SosEmailRequestBody.serializer(), payloadJson)
}

/** Maps HTTP 404 to a retryable network-class error; every other error passes through unchanged. */
internal fun retryWhileEndpointMissing(error: ApiError): ApiError =
    if (error.httpStatus == HTTP_NOT_FOUND) {
        error.copy(code = ApiError.NETWORK, message = "SOS endpoint unavailable (HTTP 404): ${error.message}")
    } else {
        error
    }

private const val HTTP_NOT_FOUND = 404

@Module
@InstallIn(SingletonComponent::class)
abstract class SosOutboxModule {
    @Binds
    @IntoMap
    @StringKey(OUTBOX_TYPE_SOS_EMAIL)
    abstract fun bindSosEmailHandler(handler: SosOutboxHandler): OutboxHandler
}
