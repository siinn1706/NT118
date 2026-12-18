package vn.uit.healthos.feature.widget

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import vn.uit.healthos.MainLaunchViewModel
import vn.uit.healthos.core.ui.IncomingSharedImage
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
import vn.uit.healthos.shouldClearPendingLaunchState
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetIntentsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun launchViewModelPersistsPendingIntentAcrossSavedStateRecreationAndKeepsIntentsMutuallyExclusive() {
        val breathingHandle = SavedStateHandle()
        val breathingVm = MainLaunchViewModel(breathingHandle)
        breathingVm.onWidgetIntent(WidgetIntents.Destination.BREATHING, chatPrompt = null)
        assertEquals(BreathingMode.CALM_478, breathingVm.state.value.pendingBreathingMode)
        assertNull(breathingVm.state.value.pendingRoute)

        val recreatedBreathing = MainLaunchViewModel(breathingHandle)
        assertEquals(BreathingMode.CALM_478, recreatedBreathing.state.value.pendingBreathingMode)
        assertNull(recreatedBreathing.state.value.pendingRoute)

        // Switching to a route destination clears the queued breathing mode.
        recreatedBreathing.onWidgetIntent(WidgetIntents.Destination.SAFETY, chatPrompt = null)
        assertNull(recreatedBreathing.state.value.pendingBreathingMode)
        assertSame(SafetyRoute, recreatedBreathing.state.value.pendingRoute)

        // Switching to CHAT stores the prompt, and switching back to BREATHING clears both route and prompt.
        recreatedBreathing.onWidgetIntent(WidgetIntents.Destination.CHAT, chatPrompt = "Nhịp tim hôm nay?")
        assertEquals(ChatRoute(prompt = "Nhịp tim hôm nay?"), recreatedBreathing.state.value.pendingRoute)
        assertNull(recreatedBreathing.state.value.pendingBreathingMode)

        val recreatedChat = MainLaunchViewModel(breathingHandle)
        assertEquals(ChatRoute(prompt = "Nhịp tim hôm nay?"), recreatedChat.state.value.pendingRoute)

        recreatedChat.onWidgetIntent(WidgetIntents.Destination.BREATHING, chatPrompt = null)
        assertEquals(BreathingMode.CALM_478, recreatedChat.state.value.pendingBreathingMode)
        assertNull(recreatedChat.state.value.pendingRoute)
        assertNull(breathingHandle.get<String?>("pending_chat_prompt"))

        // Switching from CHAT to a non-CHAT destination clears the stale prompt.
        recreatedChat.onWidgetIntent(WidgetIntents.Destination.CHAT, chatPrompt = "Hỏi bác sĩ")
        recreatedChat.onWidgetIntent(WidgetIntents.Destination.MEDS, chatPrompt = null)
        assertSame(MedsRoute, recreatedChat.state.value.pendingRoute)
        assertNull(breathingHandle.get<String?>("pending_chat_prompt"))

        recreatedChat.consumePendingWidgetRoute()
        assertNull(recreatedChat.state.value.pendingRoute)
    }

    @Test
    fun launchViewModelClearAllWipesQueuedStateAndDeletesManagedShareFile() {
        val cacheDir = tempFolder.newFolder("launch-cache")
        val sharedDir = File(cacheDir, IncomingSharedImage.SHARED_DIR_NAME).apply { mkdirs() }
        val sharedFile = File(sharedDir, "shared_${UUID.randomUUID()}.img").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
        }
        val handle = SavedStateHandle()
        val vm = MainLaunchViewModel(handle)

        vm.onWidgetIntent(WidgetIntents.Destination.CHAT, chatPrompt = "Tư vấn thuốc")
        vm.onSharedImageCaptured(cacheDir, sharedFile.absolutePath)
        assertTrue(vm.state.value.hasPending)
        assertEquals(sharedFile.absolutePath, vm.state.value.pendingSharedImagePath)

        vm.clearAll(cacheDir)

        assertFalse(vm.state.value.hasPending)
        assertNull(vm.state.value.pendingRoute)
        assertNull(vm.state.value.pendingBreathingMode)
        assertNull(vm.state.value.pendingSharedImagePath)
        assertFalse(sharedFile.exists())
    }

    @Test
    fun pendingLaunchStateClearsOnSignOutAndWheneverSignedOutWithPendingItems() {
        assertTrue(shouldClearPendingLaunchState(wasSignedIn = true, signedIn = false, hasPending = false))
        assertTrue(shouldClearPendingLaunchState(wasSignedIn = true, signedIn = false, hasPending = true))
        assertTrue(shouldClearPendingLaunchState(wasSignedIn = false, signedIn = false, hasPending = true))
        assertFalse(shouldClearPendingLaunchState(wasSignedIn = false, signedIn = false, hasPending = false))
        assertFalse(shouldClearPendingLaunchState(wasSignedIn = true, signedIn = true, hasPending = true))
        assertFalse(shouldClearPendingLaunchState(wasSignedIn = true, signedIn = null, hasPending = true))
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
