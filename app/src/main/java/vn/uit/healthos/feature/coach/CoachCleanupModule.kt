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
    fun provideCoachCleanup(repository: CoachRepository): UserDataCleanup = UserDataCleanup { repository.clearUserData() }
}
