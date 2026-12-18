package vn.uit.healthos.feature.meals

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import vn.uit.healthos.core.data.outbox.OutboxHandler
import vn.uit.healthos.core.network.ApiError
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.apiCall
import vn.uit.healthos.core.network.map
import vn.uit.healthos.feature.widget.WidgetKind
import vn.uit.healthos.feature.widget.WidgetUpdater
import javax.inject.Inject
import javax.inject.Singleton

const val OUTBOX_TYPE_MEAL_CREATE = "meal.create"
const val OUTBOX_TYPE_MEAL_DELETE = "meal.delete"

@Serializable
data class MealCreateOutboxPayload(
    val localId: String,
    val idempotencyKey: String,
    val body: MealCreateBody,
)

@Serializable
data class MealDeleteOutboxPayload(
    val mealId: String,
)

/**
 * Sends offline-queued manual meals to `POST /v1/meals`. The local pending row is kept on retryable and auth-held
 * (`401`/`403`) failures so the meal stays visible until replay, and cleaned up on success, permanent 4xx failure, or
 * [onDropped] once `maxAttempts` is exhausted.
 */
@Singleton
class MealOutboxHandler internal constructor(
    private val mealsApi: MealsApi,
    private val pendingMealDao: PendingMealDao,
    private val json: Json,
    private val onWidgetsDirty: () -> Unit = {},
) : OutboxHandler {

    @Inject
    constructor(
        mealsApi: MealsApi,
        pendingMealDao: PendingMealDao,
        widgetUpdater: WidgetUpdater,
        json: Json,
    ) : this(
        mealsApi = mealsApi,
        pendingMealDao = pendingMealDao,
        json = json,
        onWidgetsDirty = { widgetUpdater.requestUpdate(WidgetKind.DASHBOARD_DEPENDENT + WidgetKind.SMART_COACH) },
    )

    override suspend fun send(payloadJson: String): ApiResult<Unit> {
        val payload = runCatching {
            json.decodeFromString(MealCreateOutboxPayload.serializer(), payloadJson)
        }.getOrElse { e ->
            return ApiResult.Failure(ApiError(ApiError.PARSE, e.message ?: "Invalid meal payload"))
        }
        val result = apiCall(json) {
            mealsApi.createMeal(
                idempotencyKey = payload.idempotencyKey,
                body = payload.body,
            )
        }
        val shouldClear = when (result) {
            is ApiResult.Success -> true
            is ApiResult.Failure -> {
                val status = result.error.httpStatus
                val heldForAuth = status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN
                !heldForAuth && !result.error.isRetryable
            }
        }
        if (shouldClear) {
            pendingMealDao.deleteById(payload.localId)
            onWidgetsDirty()
        }
        return result.map { }
    }

    override suspend fun onDropped(payloadJson: String) {
        val payload = runCatching {
            json.decodeFromString(MealCreateOutboxPayload.serializer(), payloadJson)
        }.getOrNull() ?: return
        pendingMealDao.deleteById(payload.localId)
        onWidgetsDirty()
    }

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
    }
}

/** Replays a queued `DELETE /v1/meals/{id}`; a meal that is already gone counts as deleted. */
@Singleton
class MealDeleteOutboxHandler internal constructor(
    private val mealsApi: MealsApi,
    private val json: Json,
    private val onWidgetsDirty: () -> Unit = {},
) : OutboxHandler {

    @Inject
    constructor(
        mealsApi: MealsApi,
        widgetUpdater: WidgetUpdater,
        json: Json,
    ) : this(
        mealsApi = mealsApi,
        json = json,
        onWidgetsDirty = { widgetUpdater.requestUpdate(WidgetKind.DASHBOARD_DEPENDENT + WidgetKind.SMART_COACH) },
    )

    override suspend fun send(payloadJson: String): ApiResult<Unit> {
        val payload = runCatching {
            json.decodeFromString(MealDeleteOutboxPayload.serializer(), payloadJson)
        }.getOrElse { e ->
            return ApiResult.Failure(ApiError(ApiError.PARSE, e.message ?: "Invalid meal delete payload"))
        }
        return when (val result = apiCall(json) { mealsApi.deleteMeal(payload.mealId) }) {
            is ApiResult.Success -> {
                onWidgetsDirty()
                result
            }
            is ApiResult.Failure -> if (result.error.httpStatus == 404) {
                onWidgetsDirty()
                ApiResult.Success(Unit)
            } else {
                result
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class MealOutboxModule {
    @Binds
    @IntoMap
    @StringKey(OUTBOX_TYPE_MEAL_CREATE)
    abstract fun bindMealCreateHandler(handler: MealOutboxHandler): OutboxHandler

    @Binds
    @IntoMap
    @StringKey(OUTBOX_TYPE_MEAL_DELETE)
    abstract fun bindMealDeleteHandler(handler: MealDeleteOutboxHandler): OutboxHandler
}
