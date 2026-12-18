package vn.uit.healthos.feature.steps

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Keeps step counting tied to the signed-in account. */
@Singleton
class StepSession @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: StepCounterRepository,
) {
    /** A different account signed in: start its count from zero (see [StepCounterRepository.resetForNewAccount]). */
    suspend fun onAccountChanged() = repository.resetForNewAccount()

    /** Nobody is signed in: stop counting and invalidate the sensor baseline so signed-out steps are never credited. */
    suspend fun onSignedOut() {
        StepSensorService.stop(context)
        repository.markReanchorOnNextReading()
    }
}
