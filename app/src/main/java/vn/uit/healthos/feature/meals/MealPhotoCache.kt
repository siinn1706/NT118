package vn.uit.healthos.feature.meals

import android.content.Context
import android.net.Uri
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

/** Holds downscaled JPEG bytes for previewing after the temporary camera file is removed from disk. */
class MealPhotoPreview(val bytes: ByteArray)

/**
 * Manages temporary `meal_*.jpg` camera captures inside the app's cache directory so they are deleted right after
 * downscaling or on capture/sign-out cleanup.
 */
object MealPhotoCache {
    const val FILE_PREFIX = "meal_"
    const val FILE_SUFFIX = ".jpg"

    fun newTempFile(cacheDir: File, timestampMs: Long = System.currentTimeMillis()): File =
        File(cacheDir, "$FILE_PREFIX$timestampMs$FILE_SUFFIX")

    fun isTempMealFile(cacheDir: File, file: File): Boolean {
        if (!file.name.startsWith(FILE_PREFIX) || !file.name.endsWith(FILE_SUFFIX)) return false
        return runCatching { file.canonicalFile.parentFile == cacheDir.canonicalFile }.getOrDefault(false)
    }

    fun deleteTempFile(cacheDir: File, file: File): Boolean =
        isTempMealFile(cacheDir, file) && file.delete()

    fun deleteTempUri(cacheDir: File, uri: Uri): Boolean {
        if (uri.scheme != "file") return false
        val path = uri.path ?: return false
        return deleteTempFile(cacheDir, File(path))
    }

    fun clearAll(cacheDir: File): Int {
        val files = cacheDir.listFiles() ?: return 0
        var removed = 0
        files.forEach { file ->
            if (file.isFile && deleteTempFile(cacheDir, file)) {
                removed++
            }
        }
        return removed
    }
}

@Module
@InstallIn(SingletonComponent::class)
object MealMediaCleanupModule {
    @Provides
    @IntoSet
    fun provideMediaCacheCleanup(@ApplicationContext context: Context): UserDataCleanup = UserDataCleanup {
        withContext(Dispatchers.IO) {
            MealPhotoCache.clearAll(context.cacheDir)
            val loader = SingletonImageLoader.get(context)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
    }
}
