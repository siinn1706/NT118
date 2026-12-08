package vn.uit.healthos.feature.safety

import android.telephony.SmsManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

/**
 * Runs the SOS splitting path on a real phone and SIM, where the platform splitter may be refused for
 * lack of READ_PHONE_STATE. Nothing is sent: only the parts handed to the radio are checked.
 */
@RunWith(AndroidJUnit4::class)
class SosSmsSplitTest {

    private val smsManager: SmsManager =
        InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(SmsManager::class.java)

    @Test
    fun longVietnameseSosSplitsIntoPartsTheRadioAccepts() {
        val message = SosSmsFormatter.formatMessage(
            userName = "Nguyễn Thị Hoàng Yến",
            trigger = SosTrigger.FALL.apiValue,
            occurredAt = Instant.parse("2026-12-08T15:42:00Z"),
            location = SosLocation(lat = 10.870112, lng = 106.803089, accuracyM = 12f),
            cardUrl = "https://healthos.example/card/3f9c2a7e",
            zone = ZoneId.of("Asia/Ho_Chi_Minh"),
        )

        val parts = SmsSender.divideForSending(smsManager, message)

        assertTrue("expected a multipart SMS, got ${parts.size} part", parts.size > 1)
        parts.forEach { part ->
            assertTrue("part too long for UCS-2: ${part.length}", part.length <= SosSmsFormatter.UCS2_PART_LIMIT)
        }
        assertEquals(message, parts.joinToString(separator = ""))
    }

    @Test
    fun shortVietnameseTextStaysOneMessage() {
        val parts = SmsSender.divideForSending(smsManager, "[SOS HealthOS] Tôi cần giúp đỡ ngay.")

        assertEquals(1, parts.size)
    }
}
