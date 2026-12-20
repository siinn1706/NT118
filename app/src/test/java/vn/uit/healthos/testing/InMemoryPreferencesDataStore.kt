package vn.uit.healthos.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A [DataStore] of [Preferences] held in memory. Updates run one at a time under a [Mutex], like the file-backed
 * store, so logic and concurrency tests keep their guarantees without touching the disk (where Windows can hold a
 * lock on the temporary file and fail the atomic rename).
 */
class InMemoryPreferencesDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val mutex = Mutex()
    private val state = MutableStateFlow(initial)

    override val data: Flow<Preferences> = state.asStateFlow()

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        mutex.withLock {
            // Freeze the result so a caller holding the MutablePreferences cannot change the stored snapshot later.
            val next = transform(state.value).toMutablePreferences().toPreferences()
            state.value = next
            next
        }
}
