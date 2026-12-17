package vn.uit.healthos.feature.coach

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tells the coach that something it reads has changed (water, meals, sleep settings). It depends on nothing, so any
 * data repository can inject it without creating a cycle with [CoachRepository], which listens to it.
 */
@Singleton
class CoachTrigger @Inject constructor() {
    private val pokes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val events: Flow<Unit> get() = pokes

    fun poke() {
        pokes.tryEmit(Unit)
    }
}
