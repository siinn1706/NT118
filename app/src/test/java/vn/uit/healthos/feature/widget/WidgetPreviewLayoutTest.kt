package vn.uit.healthos.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The launcher inflates a widget preview as RemoteViews, which reject every other class, even a plain `View`. */
class WidgetPreviewLayoutTest {

    private val remoteViewsClasses = setOf("FrameLayout", "ImageView", "LinearLayout", "ProgressBar", "RelativeLayout", "TextView")

    @Test fun previewsOnlyUseViewsTheLauncherCanInflate() {
        val previews = File("src/main/res/layout").listFiles { file -> file.name.startsWith("widget_preview_") }.orEmpty()
        assertTrue("no previews found", previews.isNotEmpty())

        val rejected = previews.flatMap { file ->
            Regex("<([A-Za-z][\\w.]*)").findAll(file.readText()).map { it.groupValues[1] }
                .filterNot { it in remoteViewsClasses }
                .map { "${file.name}: $it" }
        }
        assertEquals(emptyList<String>(), rejected)
    }
}
