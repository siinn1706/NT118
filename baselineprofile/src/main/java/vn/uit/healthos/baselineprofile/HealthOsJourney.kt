package vn.uit.healthos.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/** Package of the app under test (applicationId of :app). */
const val TARGET_PACKAGE = "vn.uit.healthos"

private const val WAIT_MS = 10_000L
private const val OPTIONAL_WAIT_MS = 2_500L

// Vietnamese labels from app/src/main/res/values/strings*.xml. UiAutomator matches the text the user sees.
private const val SIGN_IN_TITLE = "Chào mừng trở lại" // auth_welcome_title
private const val TAB_HOME = "Tổng quan" // nav_home
private const val TAB_MEALS = "Bữa ăn" // nav_meals
private const val TAB_CHAT = "Bác sĩ AI" // nav_chat
private const val TAB_MEDS = "Thuốc" // nav_meds
private const val TAB_ME = "Tôi" // nav_me
private const val COACH_ASK_MORE = "Hỏi thêm" // coach_ask_more (CoachCard)
private const val CHAT_DISCLAIMER = "Trợ lý AI — chỉ mang tính tham khảo, không thay thế bác sĩ" // chat_disclaimer
private const val MEDS_ADD_PLAN = "Thêm lịch thuốc" // meds_add_plan_action
private const val MEDS_ADD_PLAN_TITLE = "Tạo lịch uống thuốc" // meds_add_plan_title
private const val MEDS_OCR_SCAN_BUTTON = "Quét vỏ thuốc / đơn thuốc" // meds_ocr_scan_button
private const val MEDS_OCR_PICK_GALLERY = "Chọn ảnh" // meds_ocr_pick_gallery
private const val SETTINGS_ENTRY = "Cài đặt" // profile_settings_title
private const val SETTINGS_SECTION = "Hiển thị" // settings_appearance_section
private const val COACH_SETTINGS_SECTION = "Smart Coach" // coach_settings_section
private const val HEALTH_CONNECT_SECTION = "Liên kết Health Connect" // hc_settings_section
private const val SAFETY_ENTRY = "An toàn" // feature_safety
private const val SAFETY_SECTION = "Kích hoạt SOS thủ công" // safety_manual_sos_title

/**
 * Waits for the first screen after a cold start. Returns true when the signed-in shell (bottom tabs) is showing and
 * false when the app stopped on sign-in or anything else (onboarding, app lock), where the journey cannot go further.
 */
fun MacrobenchmarkScope.awaitHomeOrSignIn(): Boolean {
    val firstScreen = Pattern.compile("${Pattern.quote(TAB_HOME)}|${Pattern.quote(SIGN_IN_TITLE)}")
    device.wait(Until.hasObject(By.text(firstScreen).pkg(TARGET_PACKAGE)), WAIT_MS)
    if (device.hasObject(By.text(SIGN_IN_TITLE).pkg(TARGET_PACKAGE))) return false
    return device.hasObject(By.text(TAB_HOME).pkg(TARGET_PACKAGE))
}

/**
 * Walks the five tabs, exercises `CoachCard` on Home, opens `MedPlanFormScreen` (and the offline OCR sheet) from Meds,
 * and opens Safety and Settings (scrolling through `CoachSettingsSection` and `HealthConnectSettingsSection`) from Me.
 * Requires a signed-in session. Opening Safety and OCR never triggers SOS or mutates user data.
 */
fun MacrobenchmarkScope.browseTabs() {
    openTab(TAB_HOME)
    scrollMainContent()
    exerciseCoachCard()

    openTab(TAB_MEALS)
    openTab(TAB_CHAT)

    openTab(TAB_MEDS)
    openMedPlanFormAndBack()

    openTab(TAB_ME)
    scrollMainContent()
    openFromMeAndBack(SAFETY_ENTRY, SAFETY_SECTION)
    openFromMeAndBack(
        label = SETTINGS_ENTRY,
        marker = SETTINGS_SECTION,
        scrollTargets = listOf(COACH_SETTINGS_SECTION, HEALTH_CONNECT_SECTION),
    )

    openTab(TAB_HOME)
}

private fun MacrobenchmarkScope.openTab(label: String) {
    val selector = By.text(label).pkg(TARGET_PACKAGE)
    device.wait(Until.hasObject(selector), WAIT_MS)
    retryOnStale {
        // A screen title can repeat the tab label; the tab itself is the lowest match, in the floating bar.
        val tab = device.findObjects(selector).maxByOrNull { it.visibleBounds.top }
            ?: error("Tab \"$label\" not found")
        tab.click()
    }
    // Let the tab's first frames and data load run so their code is captured too.
    device.waitForIdle()
}

/** The tallest scrollable is the screen's main column; nested horizontal rows are shorter. */
private fun MacrobenchmarkScope.mainScrollable(): UiObject2? =
    retryOnStale {
        device.findObjects(By.scrollable(true).pkg(TARGET_PACKAGE)).maxByOrNull { it.visibleBounds.height() }
    }

private fun MacrobenchmarkScope.scrollMainContent() {
    flingMainScrollable(Direction.DOWN)
    flingMainScrollable(Direction.UP)
}

private fun MacrobenchmarkScope.flingMainScrollable(direction: Direction) {
    retryOnStale {
        val list = mainScrollable() ?: return@retryOnStale
        // Keep gestures away from the floating tab bar and the system gesture areas.
        list.setGestureMargin(device.displayHeight / 5)
        list.fling(direction)
    }
    device.waitForIdle()
}

/**
 * Exercises `CoachCard` on Home by locating its non-mutating "Hỏi thêm" action (which pre-fills AI Chat without
 * sending) and returning to Home. Skips cleanly if the tile is hidden on the test account.
 */
private fun MacrobenchmarkScope.exerciseCoachCard() {
    val askMoreSelector = By.text(COACH_ASK_MORE).pkg(TARGET_PACKAGE)
    val button = findEntryInScrollable(askMoreSelector) ?: return
    clickAboveBottomBar(askMoreSelector, button)
    device.wait(Until.hasObject(By.text(CHAT_DISCLAIMER).pkg(TARGET_PACKAGE)), OPTIONAL_WAIT_MS)
    device.waitForIdle()
    openTab(TAB_HOME)
}

/**
 * Opens `MedPlanFormScreen` from the Meds tab and briefly opens `MedLabelScanSheet` to warm up `feature/meds/ocr`,
 * then backs out cleanly without saving or triggering permission dialogs.
 */
private fun MacrobenchmarkScope.openMedPlanFormAndBack() {
    val addPlanSelector = By.text(MEDS_ADD_PLAN).pkg(TARGET_PACKAGE)
    device.wait(Until.hasObject(addPlanSelector), WAIT_MS)
    val addButton = findEntryInScrollable(addPlanSelector) ?: return
    clickAboveBottomBar(addPlanSelector, addButton)
    if (!device.wait(Until.hasObject(By.text(MEDS_ADD_PLAN_TITLE).pkg(TARGET_PACKAGE)), WAIT_MS)) return
    device.waitForIdle()

    val scanSelector = By.text(MEDS_OCR_SCAN_BUTTON).pkg(TARGET_PACKAGE)
    val clickedScan = retryOnStale {
        val scanButton = device.findObject(scanSelector) ?: return@retryOnStale false
        scanButton.click()
        true
    }
    if (clickedScan) {
        val gallerySelector = By.text(MEDS_OCR_PICK_GALLERY).pkg(TARGET_PACKAGE)
        if (device.wait(Until.hasObject(gallerySelector), OPTIONAL_WAIT_MS)) {
            device.waitForIdle()
            device.pressBack()
            device.wait(Until.gone(gallerySelector), OPTIONAL_WAIT_MS)
            device.waitForIdle()
        }
    }

    flingMainScrollable(Direction.DOWN)
    device.pressBack()
    device.wait(Until.hasObject(By.text(TAB_MEDS).pkg(TARGET_PACKAGE)), WAIT_MS)
    device.waitForIdle()
}

/**
 * Opens a row of the Me tab, waits for [marker] on the new screen, scrolls through any requested [scrollTargets]
 * (or flings down once when empty), and goes back to Me.
 */
private fun MacrobenchmarkScope.openFromMeAndBack(
    label: String,
    marker: String,
    scrollTargets: List<String> = emptyList(),
) {
    val selector = By.text(label).pkg(TARGET_PACKAGE)
    val entry = findEntryInScrollable(selector)
        ?: error("Entry \"$label\" not found on the Me tab")
    clickAboveBottomBar(selector, entry)
    device.wait(Until.hasObject(By.text(marker).pkg(TARGET_PACKAGE)), WAIT_MS)
    if (scrollTargets.isEmpty()) {
        flingMainScrollable(Direction.DOWN)
    } else {
        scrollTargets.forEach { targetLabel ->
            val targetSelector = By.text(targetLabel).pkg(TARGET_PACKAGE)
            val found = findEntryInScrollable(targetSelector)
            if (found != null) {
                // Bring the section's body rows below its header into the viewport so they compose and draw.
                retryOnStale {
                    mainScrollable()?.apply {
                        setGestureMargin(device.displayHeight / 5)
                        scroll(Direction.DOWN, 0.35f)
                    }
                }
                device.waitForIdle()
            }
        }
    }
    device.pressBack()
    device.wait(Until.hasObject(By.text(TAB_ME).pkg(TARGET_PACKAGE)), WAIT_MS)
    device.waitForIdle()
}

private fun MacrobenchmarkScope.findEntryInScrollable(selector: BySelector): UiObject2? {
    device.findObject(selector)?.let { return it }
    scrollUntilEntry(selector, Direction.DOWN)?.let { return it }
    return scrollUntilEntry(selector, Direction.UP)
}

private fun MacrobenchmarkScope.scrollUntilEntry(selector: BySelector, direction: Direction): UiObject2? =
    retryOnStale {
        val list = mainScrollable() ?: return@retryOnStale device.findObject(selector)
        list.setGestureMargin(device.displayHeight / 5)
        list.scrollUntil(direction, Until.findObject(selector))
    }

/**
 * If [initial] sits inside the bottom fifth of the screen (`y > displayHeight * 4 / 5`), it can overlap the floating
 * `BottomBar`. Scroll down slightly so the item lifts into the safe tap region before clicking.
 */
private fun MacrobenchmarkScope.clickAboveBottomBar(selector: BySelector, initial: UiObject2) {
    val safeBottomY = device.displayHeight * 4 / 5
    var target: UiObject2? = initial
    var attempts = 0
    while (attempts < 3) {
        val centerY = try {
            target?.visibleCenter?.y
        } catch (_: StaleObjectException) {
            target = device.findObject(selector)
            runCatching { target?.visibleCenter?.y }.getOrNull()
        } ?: break
        if (centerY <= safeBottomY) break
        val moved = retryOnStale {
            val list = mainScrollable() ?: return@retryOnStale false
            list.setGestureMargin(device.displayHeight / 5)
            list.scroll(Direction.DOWN, 0.35f)
        }
        device.waitForIdle()
        target = device.findObject(selector)
        if (!moved || target == null) break
        attempts++
    }
    retryOnStale {
        val fresh = device.findObject(selector) ?: target ?: return@retryOnStale
        fresh.click()
    }
}

/** Retries short UIAutomator lookups/gestures when Compose recomposition invalidates a node mid-action. */
private inline fun <T> retryOnStale(maxAttempts: Int = 3, block: () -> T): T {
    var lastError: StaleObjectException? = null
    repeat(maxAttempts) {
        try {
            return block()
        } catch (e: StaleObjectException) {
            lastError = e
        }
    }
    throw lastError!!
}
