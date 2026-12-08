package vn.uit.healthos.feature.meals

import android.content.Context
import coil3.SingletonImageLoader
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import vn.uit.healthos.core.data.session.UserDataCleanup
import java.io.File

/** Meal photos the camera writes to the cache directory (`meal_<millis>.jpg`) before they are uploaded. */
object MealPhotoFiles {
    private const val PREFIX = "meal_"
    private const val SUFFIX = ".jpg"

    fun isMealPhoto(file: File): Boolean = file.isFile && file.name.startsWith(PREFIX) && file.name.endsWith(SUFFIX)

    /** Deletes every meal photo directly inside [dir] and returns how many were removed. */
    fun deleteAll(dir: File): Int = dir.listFiles().orEmpty().count { isMealPhoto(it) && it.delete() }
}

/**
 * Signing out (or another account signing in) removes the previous account's meal photos: the camera captures in
 * the cache directory and the decoded images in Coil's memory and disk caches (meal photos, avatars, chat images).
 */
@Module
@InstallIn(SingletonComponent::class)
object MealPhotoCacheModule {
    @Provides
    @IntoSet
    fun provideMealPhotoCacheCleanup(@ApplicationContext context: Context): UserDataCleanup = UserDataCleanup {
        withContext(Dispatchers.IO) {
            MealPhotoFiles.deleteAll(context.cacheDir)
            val imageLoader = SingletonImageLoader.get(context)
            imageLoader.memoryCache?.clear()
            imageLoader.diskCache?.clear()
        }
    }
}
