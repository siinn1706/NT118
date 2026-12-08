package vn.uit.healthos.feature.meals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MealPhotoCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `newTempFile creates meal jpg path inside cacheDir`() {
        val cacheDir = tempFolder.newFolder("cache")
        val file = MealPhotoCache.newTempFile(cacheDir, timestampMs = 123456L)

        assertEquals(cacheDir.canonicalFile, file.parentFile?.canonicalFile)
        assertEquals("meal_123456.jpg", file.name)
    }

    @Test
    fun `deleteTempFile deletes matching meal file inside cacheDir`() {
        val cacheDir = tempFolder.newFolder("cache")
        val meal = File(cacheDir, "meal_123.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        assertTrue(MealPhotoCache.deleteTempFile(cacheDir, meal))
        assertFalse(meal.exists())
    }

    @Test
    fun `deleteTempFile refuses non-meal files in cacheDir`() {
        val cacheDir = tempFolder.newFolder("cache")
        val avatar = File(cacheDir, "avatar.jpg").apply { writeBytes(byteArrayOf(1)) }
        val other = File(cacheDir, "meal_123.png").apply { writeBytes(byteArrayOf(2)) }

        assertFalse(MealPhotoCache.deleteTempFile(cacheDir, avatar))
        assertFalse(MealPhotoCache.deleteTempFile(cacheDir, other))
        assertTrue(avatar.exists())
        assertTrue(other.exists())
    }

    @Test
    fun `deleteTempFile refuses files outside cacheDir or traversal paths`() {
        val cacheDir = tempFolder.newFolder("cache")
        val outside = tempFolder.newFile("meal_999.jpg").apply { writeBytes(byteArrayOf(1)) }
        val traversal = File(cacheDir, "../meal_999.jpg")

        assertFalse(MealPhotoCache.deleteTempFile(cacheDir, outside))
        assertFalse(MealPhotoCache.deleteTempFile(cacheDir, traversal))
        assertTrue(outside.exists())
    }

    @Test
    fun `clearAll removes only meal temp files and keeps other cache entries`() {
        val cacheDir = tempFolder.newFolder("cache")
        val meal1 = File(cacheDir, "meal_1.jpg").apply { writeBytes(byteArrayOf(1)) }
        val meal2 = File(cacheDir, "meal_2.jpg").apply { writeBytes(byteArrayOf(2)) }
        val keep = File(cacheDir, "coil_entry.bin").apply { writeBytes(byteArrayOf(3)) }
        val subDir = File(cacheDir, "image_cache").apply { mkdirs() }
        val nestedMeal = File(subDir, "meal_nested.jpg").apply { writeBytes(byteArrayOf(4)) }

        val deleted = MealPhotoCache.clearAll(cacheDir)

        assertEquals(2, deleted)
        assertFalse(meal1.exists())
        assertFalse(meal2.exists())
        assertTrue(keep.exists())
        assertTrue(subDir.exists())
        assertTrue(nestedMeal.exists())
    }
}
