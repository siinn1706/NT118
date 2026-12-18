package vn.uit.healthos.feature.widget

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import vn.uit.healthos.MainLaunchViewModel
import vn.uit.healthos.feature.coach.breathing.BreathingMode
import vn.uit.healthos.feature.meals.SnapDestination
import vn.uit.healthos.feature.meds.MedPlanFormDestination
import vn.uit.healthos.navigation.ChatRoute
import vn.uit.healthos.navigation.HomeRoute
import vn.uit.healthos.navigation.MealsRoute
import vn.uit.healthos.navigation.MedsRoute
import vn.uit.healthos.navigation.PendingNavKind
import vn.uit.healthos.navigation.PpgRoute
import vn.uit.healthos.navigation.SafetyRoute
import vn.uit.healthos.navigation.classifyPendingRoute
import vn.uit.healthos.resolveWidgetRoute

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetIntentsTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun destinationsRoundTripThroughTheirWireNames() {
        WidgetIntents.Destination.entries.forEach { destination ->
            assertEquals(destination, WidgetIntents.Destination.fromWire(destination.wire))
        }
        assertEquals(WidgetIntents.Destination.BREATHING, WidgetIntents.Destination.fromWire("breathing"))
        assertEquals(WidgetIntents.Destination.PPG, WidgetIntents.Destination.fromWire("ppg"))
        assertEquals(WidgetIntents.Destination.SAFETY, WidgetIntents.Destination.fromWire("safety"))
        assertNull(WidgetIntents.Destination.fromWire("settings"))
        assertNull(WidgetIntents.Destination.fromWire(null))
    }

    @Test
    fun widgetAndShortcutDestinationsMapToSafeRoutes() {
        assertSame(HomeRoute, resolveWidgetRoute(WidgetIntents.Destination.HOME))
        assertSame(HomeRoute, resolveWidgetRoute(WidgetIntents.Destination.COACH))
        assertSame(MedsRoute, resolveWidgetRoute(WidgetIntents.Destination.MEDS))
        assertEquals(SnapDestination(), resolveWidgetRoute(WidgetIntents.Destination.MEAL_SNAP))
        assertEquals(ChatRoute(prompt = "Chào bác sĩ"), resolveWidgetRoute(WidgetIntents.Destination.CHAT, "Chào bác sĩ"))
        assertEquals(PpgRoute(source = null), resolveWidgetRoute(WidgetIntents.Destination.PPG))
        assertSame(SafetyRoute, resolveWidgetRoute(WidgetIntents.Destination.SAFETY))
        // Breathing is carried separately via pendingBreathingMode so HomeRoute remains a singleton data object.
        assertNull(resolveWidgetRoute(WidgetIntents.Destination.BREATHING))
    }

    @Test
    fun pendingRouteClassifierSeparatesTabsPushedScreensAndChildDestinations() {
        assertEquals(PendingNavKind.TOP_LEVEL_TAB, classifyPendingRoute(HomeRoute))
        assertEquals(PendingNavKind.TOP_LEVEL_TAB, classifyPendingRoute(MealsRoute))
        assertEquals(PendingNavKind.TOP_LEVEL_TAB, classifyPendingRoute(MedsRoute))
        assertEquals(PendingNavKind.TOP_LEVEL_TAB, classifyPendingRoute(ChatRoute()))
        assertEquals(PendingNavKind.PUSHED_SCREEN, classifyPendingRoute(PpgRoute(source = null)))
        assertEquals(PendingNavKind.PUSHED_SCREEN, classifyPendingRoute(SafetyRoute))
        assertEquals(PendingNavKind.MEALS_CHILD, classifyPendingRoute(SnapDestination()))
        assertEquals(PendingNavKind.MEDS_CHILD, classifyPendingRoute(MedPlanFormDestination()))
    }

    @Test
    fun launchViewModelPersistsBreathingAndShortcutStateInSavedStateHandle() {
        val handle = SavedStateHandle()
        val vm = MainLaunchViewModel(handle)

        vm.onWidgetIntent(WidgetIntents.Destination.BREATHING, chatPrompt = null)
        assertEquals(BreathingMode.CALM_478, vm.state.value.pendingBreathingMode)
        assertNull(vm.state.value.pendingRoute)

        vm.onWidgetIntent(WidgetIntents.Destination.SAFETY, chatPrompt = null)
        assertSame(SafetyRoute, vm.state.value.pendingRoute)

        // Simulating configuration change / process recreation with the same SavedStateHandle preserves both.
        val recreated = MainLaunchViewModel(handle)
        assertEquals(BreathingMode.CALM_478, recreated.state.value.pendingBreathingMode)
        assertSame(SafetyRoute, recreated.state.value.pendingRoute)

        recreated.consumePendingBreathing()
        recreated.consumePendingWidgetRoute()
        assertNull(recreated.state.value.pendingBreathingMode)
        assertNull(recreated.state.value.pendingRoute)
    }

    @Test
    fun promptIsOnlyReadForTheChat() {
        assertEquals("Hôm nay ăn gì?", WidgetIntents.chatPrompt("chat", "Hôm nay ăn gì?"))
        assertNull(WidgetIntents.chatPrompt("home", "Hôm nay ăn gì?"))
        assertNull(WidgetIntents.chatPrompt("breathing", "Hôm nay ăn gì?"))
        assertNull(WidgetIntents.chatPrompt("safety", "Hôm nay ăn gì?"))
        assertNull(WidgetIntents.chatPrompt(null, "Hôm nay ăn gì?"))
    }

    @Test
    fun blankPromptsAreDropped() {
        assertNull(WidgetIntents.sanitizePrompt(null))
        assertNull(WidgetIntents.sanitizePrompt(""))
        assertNull(WidgetIntents.sanitizePrompt("   \n "))
        assertNull(WidgetIntents.chatPrompt("chat", "  "))
    }

    @Test
    fun promptIsTrimmedAndStrippedOfControlCharacters() {
        assertEquals(
            "Nhịp tim\nbình thường?",
            WidgetIntents.sanitizePrompt("  Nhịp\u0000 tim\nbình\u0007 thường? \t"),
        )
    }

    @Test
    fun longPromptsAreCapped() {
        val prompt = WidgetIntents.sanitizePrompt("a".repeat(WidgetIntents.MAX_PROMPT_LENGTH + 50))

        assertEquals(WidgetIntents.MAX_PROMPT_LENGTH, prompt!!.length)
    }
}
