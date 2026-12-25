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
        assertEquals("Paracetamol", result.name)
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
    fun `meal offset hours do not become dose times and periods still apply`() {
        val result = MedLabelParser.parse("Omeprazol 20mg\nNgày uống 2 lần sáng tối, uống trước ăn 1h")
        assertEquals("Omeprazol", result.name)
        assertEquals(listOf("08:00", "20:00"), result.doseTimes)
        assertTrue(result.instructions.contains("trước ăn 1h", ignoreCase = true))
    }

    @Test
    fun `bare meal offset yields no alarm`() {
        val result = MedLabelParser.parse("Gliclazide 30mg\nUống trước ăn 2h")
        assertFalse(result.doseTimes.contains("02:00"))
        assertTrue(result.doseTimes.isEmpty())
    }

    @Test
    fun `Vietnamese dosing interval maps to three daily doses`() {
        val result = MedLabelParser.parse("Cefuroxim 500mg\nCách 8h uống 1 viên")
        assertEquals("Cefuroxim", result.name)
        assertEquals(listOf("08:00", "13:00", "20:00"), result.doseTimes)
    }

    @Test
    fun `English every N hours and q-hour abbreviations map to daily doses`() {
        val every = MedLabelParser.parse("Amoxicillin 500 mg\nTake 1 tablet every 8 hours")
        assertEquals(listOf("08:00", "13:00", "20:00"), every.doseTimes)

        val q12 = MedLabelParser.parse("Ciprofloxacin 500mg\n1 tablet q12h")
        assertEquals(listOf("08:00", "20:00"), q12.doseTimes)

        val sixHourly = MedLabelParser.parse("Ibuprofen 400mg\nMỗi 6 giờ uống 1 viên")
        assertEquals(listOf("08:00", "12:00", "17:00", "21:00"), sixHourly.doseTimes)
    }

    @Test
    fun `as-needed interval keeps the instruction but schedules nothing`() {
        val result = MedLabelParser.parse("Paracetamol 500mg\nMỗi 6h uống 1 viên khi sốt")
        assertEquals("Paracetamol", result.name)
        assertTrue(result.doseTimes.isEmpty())
        assertTrue(result.instructions, result.instructions.contains("Mỗi 6h uống 1 viên khi sốt"))
    }

    @Test
    fun `interval range and duration phrases never become clock times`() {
        val range = MedLabelParser.parse("Paracetamol 500mg\nCách 4h - 6h uống 1 viên")
        assertTrue(range.doseTimes.isEmpty())

        val duration = MedLabelParser.parse("Nifedipin 20mg\nTác dụng kéo dài 12h")
        assertTrue(duration.doseTimes.isEmpty())
    }

    @Test
    fun `eye drops are recognised as drops with percentage strength`() {
        val result = MedLabelParser.parse("LOTEPREDNOL 0,5%\nNhỏ mắt 4 lần/ngày")
        assertEquals("LOTEPREDNOL", result.name)
        assertEquals("0,5%", result.strength)
        assertEquals("drops", result.form)
        assertEquals(listOf("08:00", "12:00", "17:00", "21:00"), result.doseTimes)
    }

    @Test
    fun `English ear drops and topical cream map to drops and other`() {
        assertEquals("drops", MedLabelParser.parse("Ciprodex\nEar drops 2 times daily").form)
        assertEquals("other", MedLabelParser.parse("Fucidin 2%\nKem bôi da").form)
    }

    @Test
    fun `merged prescription row yields the drug name`() {
        val result = MedLabelParser.parse("1. Amoxicillin 500mg - Ngày uống 2 lần, mỗi lần 1 viên")
        assertEquals("Amoxicillin", result.name)
        assertEquals("500mg", result.strength)
        assertEquals(listOf("08:00", "20:00"), result.doseTimes)

        val bid = MedLabelParser.parse("Cefuroxim 500mg BID")
        assertEquals("Cefuroxim", bid.name)
        assertEquals(listOf("08:00", "20:00"), bid.doseTimes)
    }

    @Test
    fun `Rx and dosage form headers are stripped from the drug name`() {
        val rx = MedLabelParser.parse("Rx Thuốc kê đơn Amoxicillin 500mg")
        assertEquals("Amoxicillin", rx.name)
        assertEquals("500mg", rx.strength)

        val coated = MedLabelParser.parse("Viên nén bao phim Paracetamol 500mg")
        assertEquals("Paracetamol", coated.name)
        assertEquals("tablet", coated.form)
    }

    @Test
    fun `demographic lines and print stamps lose to a drug without strength`() {
        val raw = """
            Tuổi: 42
            Ngày kê: 18/12/2026 14:35
            1. Smecta
            Ngày uống 2 lần
        """.trimIndent()

        val result = MedLabelParser.parse(raw)
        assertEquals("Smecta", result.name)
        assertEquals(listOf("08:00", "20:00"), result.doseTimes)
    }

    @Test
    fun `date time stamp on an unlabelled line is not a dose time`() {
        val result = MedLabelParser.parse("Smecta\nNgày uống 2 lần\nCấp ngày 18/12/2026 14:35")
        assertEquals(listOf("08:00", "20:00"), result.doseTimes)
    }

    @Test
    fun `explicit clock times with ranges and minutes still parse`() {
        assertEquals(
            listOf("08:30", "20:00"),
            MedLabelParser.parse("Paracetamol 500mg\nUống lúc 8h30 và 20h").doseTimes,
        )
        assertEquals(listOf("08:00", "20:00"), MedLabelParser.parse("Metformin 500mg\nUống 8h - 20h").doseTimes)
        assertEquals(listOf("07:00", "19:00"), MedLabelParser.parse("Amlodipin 5mg\nSáng 7h, tối 19h").doseTimes)
    }

    @Test
    fun `foldVietnamese strips diacritics including d with stroke`() {
        assertEquals("don thuoc vien nang cung duoc si", MedLabelParser.foldVietnamese("Đơn thuốc Viên nang cứng Dược sĩ"))
    }

    @Test
    fun `day period next to an hour moves it into the afternoon or evening`() {
        val label = """
            PARACETAMOL 500 mg
            Sáng 8h, chiều 2h uống 1 viên
            Uống 2h sau ăn
        """.trimIndent()
        assertEquals(listOf("08:00", "14:00"), MedLabelParser.parse(label).doseTimes)
        assertEquals(listOf("21:00"), MedLabelParser.parse("Tối 9h uống 1 viên").doseTimes)
        assertEquals(listOf("19:30"), MedLabelParser.parse("Uống lúc 7h30 tối").doseTimes)
        assertEquals(listOf("08:00", "14:00"), MedLabelParser.parse("Uống 8h sáng 2h chiều").doseTimes)
        assertEquals(listOf("08:00", "14:00"), MedLabelParser.parse("Sáng 8h chiều 2h").doseTimes)
        assertEquals(listOf("02:00"), MedLabelParser.parse("Uống lúc 2h đêm").doseTimes)
    }

    @Test
    fun `short hour count before a meal is a gap not a clock time`() {
        assertTrue(MedLabelParser.parse("Uống 2h sau ăn").doseTimes.none { it == "02:00" })
        assertTrue(MedLabelParser.parse("Uống 1h trước ăn sáng").doseTimes.none { it == "01:00" })
        assertEquals(listOf("20:00"), MedLabelParser.parse("Uống lúc 20h trước ăn").doseTimes)
    }

    @Test
    fun `start time with a fixed interval schedules the whole day`() {
        assertEquals(listOf("00:00", "08:00", "16:00"), MedLabelParser.parse("Uống lúc 8h, cách 8h").doseTimes)
        assertEquals(
            listOf("00:00", "06:00", "12:00", "18:00"),
            MedLabelParser.parse("Uống vào 6h, cách nhau 6h").doseTimes,
        )
    }

    @Test
    fun `fractional doses stay in the instructions`() {
        assertTrue(MedLabelParser.parse("Paracetamol 500mg\nUống 1/2 viên").instructions.contains("Uống 1/2 viên"))
        assertTrue(MedLabelParser.parse("Uống ½ viên sau ăn").instructions.contains("Uống ½ viên"))
        assertTrue(MedLabelParser.parse("Mỗi lần 1/4 viên").instructions.contains("Mỗi lần 1/4 viên"))
        assertTrue(MedLabelParser.parse("Take 1/2 tablet with food").instructions.contains("Take 1/2 tablet"))
    }

    @Test
    fun `sachet pack keeps its name and grams are not read from goi`() {
        val result = MedLabelParser.parse("Gói Smecta 3g\nUống 1 gói")
        assertEquals("Smecta", result.name)
        assertEquals("3g", result.strength)
        assertEquals("other", result.form)

        // "gói" is never a gram unit, accented or not.
        assertEquals("", MedLabelParser.parse("Uống 1 gói").strength)
        assertEquals("", MedLabelParser.parse("Uong 1 goi").strength)
        // A container line without a drug name is still packaging noise.
        assertEquals("", MedLabelParser.parse("Hộp 10 gói x 3g").name)
        assertEquals("", MedLabelParser.parse("Chai 100ml").name)
    }

    @Test
    fun `form phrases around a drug name are stripped from the name`() {
        val spray = MedLabelParser.parse("Xịt mũi Avamys")
        assertEquals("Avamys", spray.name)
        assertEquals("other", spray.form)
        assertEquals("Avamys", MedLabelParser.parse("XỊT MŨI Avamys\nXịt mũi mỗi bên 2 nhát").name)

        val drops = MedLabelParser.parse("Systane Eye drops 0.5%")
        assertEquals("Systane", drops.name)
        assertEquals("0.5%", drops.strength)
        assertEquals("drops", drops.form)
        assertEquals("Systane", MedLabelParser.parse("Eye drops Systane 0.5%").name)
        assertEquals("Flixonase", MedLabelParser.parse("Flixonase Nasal spray").name)
        assertEquals("", MedLabelParser.parse("Eye drops 0.5%").name)
        assertEquals("", MedLabelParser.parse("Xịt mũi mỗi bên 2 nhát").name)
    }

    @Test
    fun `suppositories are not tablets`() {
        val result = MedLabelParser.parse("Viên đặt Polygynax\nĐặt 1 viên trước khi ngủ")
        assertEquals("other", result.form)
        assertEquals("Polygynax", result.name)
        assertEquals("other", MedLabelParser.parse("Efferalgan 150mg\nViên đặt hậu môn").form)
    }

    @Test(timeout = 10_000)
    fun `huge ocr input yields a bounded name`() {
        val oneLine = MedLabelParser.parse("A".repeat(120_000) + " 500mg")
        assertTrue(oneLine.name.length <= 80)

        val words = MedLabelParser.parse(("Paracetamol extra ").repeat(7_000) + "500mg\nUống 2 lần/ngày")
        assertTrue(words.name.length <= 80)
        assertTrue(words.name.startsWith("Paracetamol extra"))
        assertFalse(words.name.endsWith(" "))
        assertTrue(words.name.endsWith("extra") || words.name.endsWith("Paracetamol"))

        val manyLines = MedLabelParser.parse("Uống lúc 8h\n".repeat(50_000))
        assertEquals(listOf("08:00"), manyLines.doseTimes)

        // A normal label is unaffected by the caps.
        assertEquals("Amoxicillin", MedLabelParser.parse("Amoxicillin 500mg\nUống 1 viên").name)
    }

    @Test
    fun `calling a doctor is not a sachet`() {
        val label = """
            Paracetamol 500mg
            Viên nén
            Uống 1 viên khi sốt, nếu sốt cao gọi người nhà
        """.trimIndent()
        assertEquals("tablet", MedLabelParser.parse(label).form)
    }

    @Test
    fun `a day period before an hour wins over a meal gap after it`() {
        assertEquals(listOf("14:00"), MedLabelParser.parse("Paracetamol 500mg\nChiều 2h sau ăn").doseTimes)
        assertEquals(listOf("14:00"), MedLabelParser.parse("Paracetamol 500mg\nUống 2h chiều sau ăn").doseTimes)
        // "sáng" belongs to 8h here, so "2h sau ăn" stays a gap after the meal.
        assertEquals(listOf("08:00"), MedLabelParser.parse("Paracetamol 500mg\nUống 8h sáng, 2h sau ăn").doseTimes)
    }

    @Test
    fun `twelve at night is midnight`() {
        assertEquals(listOf("00:00"), MedLabelParser.parse("Paracetamol 500mg\nUống lúc 12h đêm").doseTimes)
        assertEquals(listOf("00:00"), MedLabelParser.parse("Paracetamol 500mg\nTối 12h").doseTimes)
        assertEquals(listOf("12:00"), MedLabelParser.parse("Paracetamol 500mg\nTrưa 12h").doseTimes)
    }

    @Test
    fun `an as-needed line with a clock time sets no reminder`() {
        assertEquals(emptyList<String>(), MedLabelParser.parse("Paracetamol 500mg\nUống 8h cách 8h khi sốt").doseTimes)
        assertEquals(
            emptyList<String>(),
            MedLabelParser.parse("Paracetamol 500mg\nKhi sốt trên 38 độ: sáng 8h, tối 8h").doseTimes,
        )
        assertEquals(emptyList<String>(), MedLabelParser.parse("Paracetamol 500mg\nKhi đau: uống sáng, tối").doseTimes)
    }

    @Test
    fun `mixed and invalid fractions in doses`() {
        val mixed = MedLabelParser.parse("Paracetamol 500mg\nUống 1 1/2 viên sau ăn")
        assertTrue(mixed.instructions, mixed.instructions.contains("1 1/2 viên"))
        val zero = MedLabelParser.parse("Paracetamol 500mg\nUống 3/0 viên")
        assertFalse(zero.instructions, zero.instructions.contains("3/0"))
    }

    @Test
    fun `a sachet word after the name is a sachet, not part of the name`() {
        val result = MedLabelParser.parse("Smecta gói 3g\nUống 1 gói x 3 lần/ngày")
        assertEquals("Smecta", result.name)
        assertEquals("3g", result.strength.replace(" ", ""))
        assertEquals("other", result.form)
    }

    @Test
    fun `cream and syrup phrases are stripped from the name`() {
        assertEquals("Fucidin", MedLabelParser.parse("Kem bôi Fucidin\nBôi 2 lần/ngày").name)
        assertEquals("Fucidin", MedLabelParser.parse("Kem bôi da Fucidin 2%").name)
        assertEquals("Prospan", MedLabelParser.parse("Siro ho Prospan\nUống 5ml x 3 lần/ngày").name)
    }

    @Test
    fun `a drug name starting with Da keeps its letters after a cream header`() {
        assertEquals("Daktarin", MedLabelParser.parse("Kem bôi Daktarin 2%").name)
        assertEquals("Daivonex", MedLabelParser.parse("Thuốc mỡ Daivonex").name)
    }

    @Test
    fun `external-use headers are stripped from the name`() {
        assertEquals("Fucidin", MedLabelParser.parse("Thuốc bôi ngoài da Fucidin 2%").name)
        assertEquals("Fucidin", MedLabelParser.parse("Kem bôi ngoài da Fucidin 2%").name)
        assertEquals("Nizoral", MedLabelParser.parse("Kem bôi da đầu Nizoral 2%").name)
        val external = MedLabelParser.parse("Thuốc dùng ngoài da Fucidin 2%")
        assertEquals("Fucidin", external.name)
        assertEquals("other", external.form)
    }

    @Test
    fun `an as-needed sentence after a fixed schedule keeps the schedule`() {
        assertEquals(
            listOf("08:00", "20:00"),
            MedLabelParser.parse("Paracetamol 500mg\nSáng 8h, tối 8h. Khi sốt uống thêm").doseTimes,
        )
        assertEquals(
            listOf("08:00", "20:00"),
            MedLabelParser.parse("Paracetamol 500mg\nSáng, tối. Khi sốt uống thêm 1 viên").doseTimes,
        )
        assertEquals(
            listOf("08:00", "20:00"),
            MedLabelParser.parse("Paracetamol 500mg\nNgày 2 lần sáng tối, khi đau tăng liều").doseTimes,
        )
        assertEquals(
            emptyList<String>(),
            MedLabelParser.parse("Paracetamol 500mg\nKhi sốt trên 38 độ: sáng 8h, tối 8h").doseTimes,
        )
    }

    @Test
    fun `face-cream and external-use headers leave only the drug`() {
        assertEquals("Klenzit", MedLabelParser.parse("Kem bôi da mặt Klenzit").name)
        // "mặt" is a body part only after "da"; on its own it may start the drug name.
        assertEquals("Mặt trời", MedLabelParser.parse("Kem bôi Mặt trời 2%").name)
        val solution = MedLabelParser.parse("Dung dịch dùng ngoài Betadine 10%")
        assertEquals("Betadine", solution.name)
        assertEquals("other", solution.form)
        val external = MedLabelParser.parse("Thuốc dùng ngoài Betadine 10%")
        assertEquals("Betadine", external.name)
        assertEquals("other", external.form)
    }

    @Test
    fun `a dose sentence beside an expiry date still sets the reminder`() {
        assertEquals(listOf("08:00"), MedLabelParser.parse("Paracetamol 500mg\nHSD 21.12.2026. Sáng 8h").doseTimes)
        assertEquals(emptyList<String>(), MedLabelParser.parse("Paracetamol 500mg\nNhà thuốc ABC. Mở cửa 7h").doseTimes)
    }

    @Test
    fun `an as-needed spacing before a comma sets no reminder`() {
        val none = emptyList<String>()
        assertEquals(none, MedLabelParser.parse("Paracetamol 500mg\nUống 1 viên mỗi 6 giờ, khi sốt").doseTimes)
        assertEquals(
            none,
            MedLabelParser.parse("Ibuprofen 400mg\nTake 1 tablet every 6 hours, as needed for pain").doseTimes,
        )
        assertEquals(
            listOf("08:00", "20:00"),
            MedLabelParser.parse("Paracetamol 500mg\nNgày 2 lần sáng tối, khi đau tăng liều").doseTimes,
        )
    }

    @Test
    fun `headers stop at a word end`() {
        assertEquals("Sirolimus", MedLabelParser.parse("Sirolimus 1mg").name)
        assertEquals("Hoastex", MedLabelParser.parse("Siro Hoastex 100ml").name)
        assertEquals("Prospan", MedLabelParser.parse("Siro ho Prospan").name)
    }

    @Test
    fun `an hour and minutes after a meal is a gap, not a clock time`() {
        assertEquals(emptyList<String>(), MedLabelParser.parse("Paracetamol 500mg\nUống 1h30 sau ăn").doseTimes)
        assertEquals(listOf("13:30"), MedLabelParser.parse("Paracetamol 500mg\nChiều 1h30 sau ăn").doseTimes)
    }

    @Test
    fun `misread accents on uong are repaired and the pack count is read`() {
        val result = MedLabelParser.parse(
            "AMOXICILLIN 500mg\nViên nang\nUông 1 viên lúc 07:30 và 19:30\nUổng sau ăn. Số lượng: 20 viên",
        )
        assertEquals("Uống 1 viên, Uống sau ăn", result.instructions)
        assertEquals(20, result.supplyUnits)
        assertEquals(listOf("07:30", "19:30"), result.doseTimes)
    }

    @Test
    fun `only a count of units is a pack count`() {
        fun supply(line: String) = MedLabelParser.parse("Paracetamol 500mg\n$line").supplyUnits

        assertEquals(30, supply("SL: 30"))
        assertEquals(12, supply("So luong 12 goi"))
        assertEquals(null, supply("Số lượng: 2 hộp"))
        assertEquals(null, supply("SL: 2 x 10 viên"))
        assertEquals(null, supply("SL: 1 viên/lần"))
        assertEquals(null, supply("Uống 2 viên"))
    }

    @Test
    fun `pharmacy opening hours are not dose times`() {
        assertEquals(
            emptyList<String>(),
            MedLabelParser.parse("Paracetamol 500mg\nNhà thuốc ABC. Sáng 7h - Tối 22h").doseTimes,
        )
        assertEquals(
            listOf("08:00"),
            MedLabelParser.parse("Paracetamol 500mg\nNhà thuốc ABC, mở cửa 7h đến 22h. Sáng 8h").doseTimes,
        )
    }

    @Test
    fun `a minimum spacing is a limit, not a schedule`() {
        val result = MedLabelParser.parse(
            "Paracetamol 500mg\nUống 1 viên lúc 8h, cách nhau ít nhất 4 giờ, không quá 4 lần/ngày",
        )
        assertEquals(listOf("08:00"), result.doseTimes)
        assertEquals(listOf("00:00", "08:00", "16:00"), MedLabelParser.parse("Paracetamol 500mg\nUống lúc 8h, cách 8h").doseTimes)
    }
}
