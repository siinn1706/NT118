package vn.uit.healthos.feature.meals

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MealPhotoFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `deletes captured meal photos and leaves other cache files alone`() {
        tmp.newFile("meal_1700000000000.jpg")
        tmp.newFile("meal_1700000000001.jpg")
        tmp.newFile("chat.jpg")
        tmp.newFile("meal_notes.txt")
        tmp.newFolder("image_cache")

        assertEquals(2, MealPhotoFiles.deleteAll(tmp.root))
        assertEquals(setOf("chat.jpg", "meal_notes.txt", "image_cache"), tmp.root.list()!!.toSet())
    }

    @Test
    fun `an empty or missing directory deletes nothing`() {
        assertEquals(0, MealPhotoFiles.deleteAll(tmp.root))
        assertEquals(0, MealPhotoFiles.deleteAll(tmp.root.resolve("missing")))
    }
}
