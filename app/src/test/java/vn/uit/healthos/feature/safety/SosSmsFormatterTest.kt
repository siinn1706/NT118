package vn.uit.healthos.feature.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SosSmsFormatterTest {

    private val saigon = ZoneId.of("Asia/Saigon")

    @Test
    fun fallMessageCarriesLocalTimeLocationAndCard() {
        val msg = SosSmsFormatter.formatMessage(
            userName = "Nguyễn Văn An",
            trigger = SosTrigger.FALL.apiValue,
            occurredAt = Instant.parse("2026-11-23T05:30:00Z"),
            location = SosLocation(10.8700, 106.8031, 8.0f),
            cardUrl = "https://healthos.example.com/e/abc123token",
            zone = saigon,
        )
        assertTrue(msg.startsWith("[SOS HealthOS] Nguyễn Văn An phát hiện té ngã lúc 12:30 23/11."))
        assertTrue(msg.contains("maps.google.com/?q=10.87,106.8031"))
        assertTrue(msg.contains("https://healthos.example.com/e/abc123token"))
    }

    @Test
    fun manualMessageWithoutLocationOrCardFallsBackToDefaultName() {
        val msg = SosSmsFormatter.formatMessage(
            userName = " ",
            trigger = SosTrigger.MANUAL.apiValue,
            occurredAt = Instant.parse("2026-11-23T05:30:00Z"),
            location = null,
            cardUrl = null,
            zone = saigon,
        )
        assertEquals("[SOS HealthOS] Người dùng kích hoạt SOS khẩn cấp lúc 12:30 23/11.", msg)
        assertFalse(msg.contains("Vị trí"))
    }

    @Test
    fun shortVietnameseTextStaysOneUcs2Message() {
        val text = "[SOS HealthOS] Tôi cần giúp đỡ ngay."
        assertEquals(listOf(text), SosSmsFormatter.splitUcs2(text))
    }

    @Test
    fun longVietnameseSosSplitsIntoUcs2PartsThatRebuildTheMessage() {
        val msg = SosSmsFormatter.formatMessage(
            userName = "Nguyễn Thị Hoàng Yến",
            trigger = SosTrigger.FALL.apiValue,
            occurredAt = Instant.parse("2026-12-08T15:42:00Z"),
            location = SosLocation(lat = 10.870112, lng = 106.803089, accuracyM = 12f),
            cardUrl = "https://healthos.example/card/3f9c2a7e",
            zone = saigon,
        )

        val parts = SosSmsFormatter.splitUcs2(msg)

        assertTrue(msg.length > SosSmsFormatter.UCS2_SINGLE_LIMIT)
        assertEquals((msg.length + 66) / 67, parts.size)
        assertTrue(parts.all { it.length <= SosSmsFormatter.UCS2_PART_LIMIT })
        assertEquals(msg, parts.joinToString(separator = ""))
    }

    @Test
    fun splitNeverCutsASurrogatePair() {
        val ambulance = "🚑"
        val msg = "a".repeat(66) + ambulance + "b".repeat(10)

        val parts = SosSmsFormatter.splitUcs2(msg)

        assertEquals("a".repeat(66), parts[0])
        assertTrue(parts[1].startsWith(ambulance))
        assertEquals(msg, parts.joinToString(separator = ""))
    }

    @Test
    fun olderLocationFixIncludesLocalFixTime() {
        val occurredAt = Instant.parse("2026-11-23T05:30:00Z") // 12:30 Saigon
        val tenMinEarlier = occurredAt.minusSeconds(10 * 60).toEpochMilli()
        val msg = SosSmsFormatter.formatMessage(
            userName = "Nguyễn Văn An",
            trigger = SosTrigger.MANUAL.apiValue,
            occurredAt = occurredAt,
            location = SosLocation(10.8700, 106.8031, 8.0f, fixTimeMs = tenMinEarlier),
            cardUrl = null,
            zone = saigon,
        )
        assertTrue(msg.contains("Vị trí (lúc 12:20): https://maps.google.com/?q=10.87,106.8031"))
    }
}
