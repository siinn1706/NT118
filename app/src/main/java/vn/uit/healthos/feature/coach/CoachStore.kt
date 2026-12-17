package vn.uit.healthos.feature.coach

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private val Context.coachDataStore: DataStore<Preferences> by preferencesDataStore(name = "healthos_coach")

/**
 * The one DataStore file the coach keeps its state in: the phone-derived sleep window, the current nudge and the
 * notification log. It belongs to the signed-in account and is wiped on sign-out.
 */
@Singleton
class CoachStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    val dataStore: DataStore<Preferences> get() = context.coachDataStore
}
