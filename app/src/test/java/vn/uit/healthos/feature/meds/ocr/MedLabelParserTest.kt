package vn.uit.healthos.feature.meds.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MedLabelParserTest {

    @Test
    fun `empty and whitespace input yields empty label with zero confidence`() {
        val empty = MedLabelParser.parse("")
        assertEquals("", empty.name)
        assertEquals("", empty.strength)
        assertEquals("tablet", empty.form)
        assertTrue(empty.doseTimes.isEmpty())
        assertEquals("", empty.instructions)
        assertEquals(0f, empty.confidence, 0.0001f)
        assertFalse(empty.hasUsefulData)

        val spaces = MedLabelParser.parse("   \n\t  \n ")
        assertFalse(spaces.hasUsefulData)
        assertEquals(0f, spaces.confidence, 0.0001f)
    }

    @Test
    fun `parses Vietnamese accented tablet blister pack`() {
        val raw = """
            PARACETAMOL 500 mg
            Viên nén
            Ngày uống 2 lần, mỗi lần 1 viên sau ăn
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("PARACETAMOL", result.name)
        assertEquals("500 mg", result.strength)
        assertEquals("tablet", result.form)
        assertEquals(listOf("08:00", "20:00"), result.doseTimes)
        assertTrue(result.instructions.contains("mỗi lần 1 viên", ignoreCase = true))
        assertTrue(result.instructions.contains("sau ăn", ignoreCase = true))
        assertTrue(result.confidence >= 0.9f)
    }

    @Test
    fun `parses unaccented Vietnamese OCR output and strips pharmacy and NSX HSD noise`() {
        val raw = """
            NHA THUOC AN KHANG
            SDT: 0901 234 567
            Metformin HCl 850mg
            Vien nen bao phim
            Sang 1 vien, Toi 1 vien sau an
            NSX: 01/02/2025
            HSD: 01/02/2028
            SDK: VD-12345-20
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Metformin HCl", result.name)
        assertEquals("850mg", result.strength)
        assertEquals("tablet", result.form)
        assertEquals(listOf("08:00", "20:00"), result.doseTimes)
        assertTrue(result.instructions.contains("sau an", ignoreCase = true))
    }

    @Test
    fun `parses English capsule label with TID frequency`() {
        val raw = """
            AMOXICILLIN 500 mg
            Capsules USP
            Take 1 capsule 3 times daily (TID) before meals
            Exp: 12/2027
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("AMOXICILLIN", result.name)
        assertEquals("500 mg", result.strength)
        assertEquals("capsule", result.form)
        assertEquals(listOf("08:00", "13:00", "20:00"), result.doseTimes)
        assertTrue(result.instructions.contains("Take 1 capsule", ignoreCase = true))
        assertTrue(result.instructions.contains("before meals", ignoreCase = true))
    }

    @Test
    fun `parses Vietnamese capsule with explicit h times and mcg strength`() {
        val raw = """
            Omeprazole 20 mcg
            Viên nang cứng
            Uống lúc 8h30 và 20h trước ăn
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Omeprazole", result.name)
        assertEquals("20 mcg", result.strength)
        assertEquals("capsule", result.form)
        assertEquals(listOf("08:30", "20:00"), result.doseTimes)
        assertTrue(result.instructions.contains("trước ăn", ignoreCase = true))
    }

    @Test
    fun `parses compound mg per ml syrup and prioritizes compound concentration over bottle volume`() {
        val raw = """
            BỆNH VIỆN ĐẠI HỌC Y DƯỢC
            ĐƠN THUỐC
            Bác sĩ: Nguyễn Văn A
            1. Siro Paracetamol 250mg/5ml
            Chai 100ml
            Uống lúc 07:00, 13:00, 19:00
            Mỗi lần 5ml sau ăn
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Siro Paracetamol", result.name)
        assertEquals("250mg/5ml", result.strength)
        assertEquals("liquid", result.form)
        assertEquals(listOf("07:00", "13:00", "19:00"), result.doseTimes)
        assertTrue(result.instructions.contains("Mỗi lần 5ml", ignoreCase = true))
        assertTrue(result.instructions.contains("sau ăn", ignoreCase = true))
    }

    @Test
    fun `explicit clock times override period keywords`() {
        val raw = """
            Amlodipine 5mg
            Viên nén
            Sáng 07:15, tối 21:30
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Amlodipine", result.name)
        assertEquals("5mg", result.strength)
        assertEquals(listOf("07:15", "21:30"), result.doseTimes)
    }

    @Test
    fun `parses all four period keywords sang trua chieu toi`() {
        val raw = """
            Alpha Choay 21 microkatals
            Sáng, trưa, chiều, tối
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals(listOf("08:00", "12:00", "17:00", "20:00"), result.doseTimes)
    }

    @Test
    fun `parses 1 lan per ngay and QD frequency`() {
        val vi = MedLabelParser.parse("Atorvastatin 10mg\n1 lần/ngày")
        assertEquals("Atorvastatin", vi.name)
        assertEquals("10mg", vi.strength)
        assertEquals(listOf("08:00"), vi.doseTimes)

        val en = MedLabelParser.parse("Rosuvastatin 20 mg\nQD")
        assertEquals("Rosuvastatin", en.name)
        assertEquals("20 mg", en.strength)
        assertEquals(listOf("08:00"), en.doseTimes)
    }

    @Test
    fun `parses BID and compound mg per mg strength`() {
        val raw = """
            Augmentin 875mg/125mg
            Viên nén bao phim
            BID sau ăn
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Augmentin", result.name)
        assertEquals("875mg/125mg", result.strength)
        assertEquals("tablet", result.form)
        assertEquals(listOf("08:00", "20:00"), result.doseTimes)
    }

    @Test
    fun `parses liquid forms dung dich hon dich ong uong and bare ml`() {
        val solution = MedLabelParser.parse("Vitamin D3 1000 IU\nDung dịch uống")
        assertEquals("Vitamin D3", solution.name)
        assertEquals("1000 IU", solution.strength)
        assertEquals("liquid", solution.form)

        val suspension = MedLabelParser.parse("Gaviscon 10ml\nHỗn dịch uống sau ăn")
        assertEquals("liquid", suspension.form)
        assertEquals("10ml", suspension.strength)

        val ampoule = MedLabelParser.parse("Enterogermina\nỐng uống 5ml")
        assertEquals("Enterogermina", ampoule.name)
        assertEquals("liquid", ampoule.form)

        val bareMl = MedLabelParser.parse("Prospan 5ml\n2 lần/ngày")
        assertEquals("liquid", bareMl.form)
    }

    @Test
    fun `parses percentage strength and prioritizes it over bottle ml`() {
        val raw = """
            Natri Clorid 0.9%
            Dung dịch
            Chai 500ml
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Natri Clorid", result.name)
        assertEquals("0.9%", result.strength)
        assertEquals("liquid", result.form)
    }

    @Test
    fun `parses Vietnamese decimal comma strength and ug unit`() {
        val raw = """
            Levothyroxine 0,05 mg
            Mỗi lần 1 viên trước ăn
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Levothyroxine", result.name)
        assertEquals("0,05 mg", result.strength)
        assertTrue(result.instructions.contains("trước ăn", ignoreCase = true))

        val ug = MedLabelParser.parse("Vitamin B12 500 ug")
        assertEquals("500 ug", ug.strength)
    }

    @Test
    fun `ignores administrative packaging and date noise lines when no drug is present`() {
        val raw = """
            NHÀ THUỐC LONG CHÂU
            ĐƠN THUỐC
            Bệnh viện Chợ Rẫy
            Bác sĩ Trần Minh
            Số ĐK: VD-34567-21
            Hộp 10 vỉ x 10 viên
            NSX: 15/03/2025
            HSD: 15/03/2028
            Hạn dùng: 36 tháng
            0912-345-678
            12/06/2026
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("", result.name)
        assertEquals("", result.strength)
        assertTrue(result.doseTimes.isEmpty())
        assertFalse(result.hasUsefulData)
    }

    @Test
    fun `strips prescription Rp prefix and trailing redundant form and strength from drug name`() {
        val raw = """
            PHÒNG KHÁM ĐA KHOA
            Rp/ Panadol Extra 500mg viên nén bao phim
            Uống 1 viên/lần, 3 lần/ngày sau ăn
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Panadol Extra", result.name)
        assertEquals("500mg", result.strength)
        assertEquals("tablet", result.form)
        assertEquals(listOf("08:00", "13:00", "20:00"), result.doseTimes)
    }

    @Test
    fun `defaults form to tablet when no dosage form keyword appears`() {
        val raw = """
            Losartan Potassium 50 mg
            1 lần/ngày
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Losartan Potassium", result.name)
        assertEquals("50 mg", result.strength)
        assertEquals("tablet", result.form)
        assertEquals(listOf("08:00"), result.doseTimes)
    }

    @Test
    fun `foldVietnamese strips diacritics including d with stroke`() {
        assertEquals("don thuoc vien nang cung duoc si", MedLabelParser.foldVietnamese("Đơn thuốc Viên nang cứng Dược sĩ"))
    }
}
