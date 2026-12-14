package vn.uit.healthos.feature.coach

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import vn.uit.healthos.core.data.session.UserDataCleanup

@Module
@InstallIn(SingletonComponent::class)
object CoachCleanupModule {
    @Provides
    @IntoSet
    fun provideCoachCleanup(repository: CoachRepository, notifier: CoachNotifier): UserDataCleanup =
        object : UserDataCleanup {
            override suspend fun clear() = repository.clearUserData()

            // An expired session keeps the coach's data, but its notifications must not stay on the lock screen.
            override suspend fun onSessionEnded() = notifier.cancelAll()
        }
}
