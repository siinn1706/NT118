package vn.uit.healthos.core.designsystem.motion

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedBoundsTest {

    @Test
    fun `growing shared bounds open like a platter and shrinking ones close`() {
        val card = Rect(20f, 400f, 200f, 520f)
        val screen = Rect(0f, 0f, 400f, 800f)
        assertEquals(LiquidSprings.OpenPlatter, sharedBoundsSpring(card, screen))
        assertEquals(LiquidSprings.ClosePlatter, sharedBoundsSpring(screen, card))
    }
}
