package vn.uit.healthos.feature.meds.ocr

import java.text.Normalizer
import java.util.Locale

/** Structured medication fields extracted offline from raw OCR text. */
data class ParsedMedLabel(
    val name: String = "",
    val strength: String = "",
    val form: String = "tablet",
    val doseTimes: List<String> = emptyList(),
    val instructions: String = "",
    /** Units in the pack when the label states a count ("Số lượng: 20 viên"). */
    val supplyUnits: Int? = null,
    val confidence: Float = 0f,
) {
    val hasUsefulData: Boolean
        get() = name.isNotBlank() || strength.isNotBlank() || doseTimes.isNotEmpty() || instructions.isNotBlank()
}

/**
 * Pure-Kotlin heuristic parser for Vietnamese (accented or unaccented) and English medication packaging and
 * prescription OCR text. Contains zero Android SDK imports so it stays 100% JVM unit-testable.
 */
object MedLabelParser {

    private val COMBINING_MARKS = Regex("\\p{M}+")

    // Matches strengths like "500 mg", "5mg/5ml", "875mg/125mg", "20 mcg", "1000 IU", "0.5%", "0,05 mg".
    // Letter units must not run into another letter so "gram" or the "g" of "gói" never reads as grams. The guard is
    // a Unicode-aware lookaround rather than `\b`, which treats accented letters as non-word characters on newer JVMs.
    private val STRENGTH_REGEX = Regex(
        """(?i)(?<![\p{L}\p{N}_])\d+(?:[.,]\d+)?\s*(?:(?:mg|mcg|ug|µg|g|ml|iu|ui)(?![\p{L}\p{N}\p{M}_])|%)""" +
            """(?:\s*/\s*\d+(?:[.,]\d+)?\s*(?:mg|ml)(?![\p{L}\p{N}\p{M}_]))?""",
    )

    // OCR text beyond these bounds is not a medication label; capping keeps parse cost linear and small.
    private const val MAX_INPUT_CHARS = 8_000
    private const val MAX_INPUT_LINES = 200
    private const val MAX_NAME_LENGTH = 80

    // Explicit 24-hour clock times: "07:00", "7:30", "20:00".
    private val COLON_TIME_REGEX = Regex("""(?<!\d)([01]?\d|2[0-3]):([0-5]\d)(?!\d)""")

    // Vietnamese "Xh" / "XhYY" clock times: "8h30", "20h", "7H15".
    private val H_TIME_REGEX = Regex("""(?i)(?<![a-z0-9])([01]?\d|2[0-3])\s*h(?:\s*([0-5]\d))?(?![a-z0-9])""")

    // An hour count right after an interval or meal cue is a duration, not a clock time: "trước ăn 1h", "cách 8h",
    // "mỗi 6h", "kéo dài 12h", "every 8h", and the second bound of "cách 4h - 6h". Matched against the folded text
    // just before the "Xh" token; "lúc"/"vào" are absolute and never match.
    private val DURATION_CUE_BEFORE = Regex(
        """(?<![a-z0-9])(?:(?:truoc|sau)(?:\s+bua)?\s+an|cach(?:\s+nhau)?(?:\s+it\s+nhat)?(?:\s+moi)?|cach\s+bua\s+an|moi|trong(?:\s+vong)?|keo\s+dai|tac\s+dung|every|after|before|for)(?:\s+khoang)?\s*(?:\d{1,2}\s*h?\s*[-–]\s*)?$""",
    )
    private const val DURATION_CUE_WINDOW = 28

    // "8h/lần", "8h một lần": an interval written after the hour count.
    private val DURATION_CUE_AFTER = Regex("""^\s*(?:/\s*lan|mot\s+lan)\b""")

    // "2h sau ăn", "1h trước bữa ăn": a short gap to a meal. Larger hours ("20h trước ăn") stay clock times.
    private val MEAL_GAP_AFTER = Regex("""^\s*(?:(?:truoc|sau)(?:\s+(?:bua|khi))?\s+an|(?:before|after)\s+meals?)\b""")
    private const val MAX_MEAL_GAP_HOURS = 3
    private const val DURATION_CUE_AFTER_WINDOW = 15

    // Prescription print/visit stamps such as "18/12/2026 14:35" must not become dose times.
    private val DATE_TIME_REGEX = Regex(
        """(?:\b\d{1,2}[./-]\d{1,2}[./-]\d{2,4}|\b\d{1,2}[./-]\d{4})\b(?:\s*[,-]?\s*(?:luc\s*)?(?:[01]?\d|2[0-3])\s*[:h]\s*[0-5]\d)?""",
    )

    // Dosing intervals ("cách 8h", "mỗi 6 giờ", "every 8 hours", "q8h"). A range ("cách 4-6h") is matched separately.
    private val INTERVAL_RANGE_REGEX = Regex(
        """\b(?:cach(?:\s+nhau)?(?:\s+moi)?|moi)\s*\d{1,2}\s*(?:h|gio|tieng)?\s*[-–]\s*\d{1,2}\s*(?:h|gio|tieng)\b""",
    )
    private val INTERVAL_HOURS_REGEXES = listOf(
        Regex("""\b(?:cach(?:\s+nhau)?(?:\s+it\s+nhat)?(?:\s+moi)?|moi)\s*(\d{1,2})\s*(?:h|gio|tieng)\b"""),
        Regex("""\bevery\s+(\d{1,2})\s*(?:h|hrs?|hours?)\b"""),
        Regex("""\bq\s*(\d{1,2})\s*h\b"""),
    )

    private val SENTENCE_END = Regex("""[.;](?=\s|$)""")

    // A minimum spacing ("cách nhau ít nhất 4 giờ", "at least 6 hours apart") limits as-needed doses; it is no schedule.
    private val MIN_INTERVAL_REGEX = Regex("""\b(?:it\s+nhat|toi\s+thieu|at\s+least)\b""")

    // Opening hours on a pharmacy line ("Sáng 7h - Tối 22h", "7h đến 22h") are not dose times.
    private val TIME_RANGE_REGEX = Regex(
        """\d{1,2}\s*(?:h|gio|:)\s*\d{0,2}\s*(?:[-–~]|den)\s*(?:(?:sang|trua|chieu|toi|dem)\s*)?\d{1,2}\s*(?:h|gio|:)""",
    )

    // As-needed dosing: no fixed reminder times may be derived from such a line.
    private val PRN_REGEX = Regex(
        """\bkhi\s+(?:sot|dau|can|ho|buon\s+non|non|kho\s+tho|tieu\s+chay|met)\b|\bneu\s+(?:sot|dau)\b|\bas\s+needed\b|\bprn\b""",
    )

    // Leading dosage-form / Rx headers in front of the drug name ("Viên nén bao phim Paracetamol 500mg",
    // "Rx Thuốc kê đơn Amoxicillin 500mg"), matched on folded text.
    private val LEADING_FORM_PREFIX = Regex(
        """^(?:\s*(?:rx\b\.?|thuoc\s+ke\s+don|thuoc\s+nho\s+(?:mat|mui|tai)|nho\s+(?:mat|mui|tai)|thuoc\s+xit(?:\s+(?:mui|hong))?|xit\s+(?:mui|hong)|(?:eye|ear|nasal)\s+drops|nasal\s+spray|vien\s+dat(?:\s+(?:am\s+dao|hau\s+mon))?|(?:thuoc|kem|dung\s+dich)\s+(?:boi|mo|dung)(?:\s+ngoai)?(?:\s+da(?:\s+(?:dau|mat))?)?|siro(?:\s+ho)?|vien\s+nen(?:\s+bao(?:\s+phim|\s+duong)?)?(?:\s+tan\s+trong\s+ruot)?|vien\s+nang(?:\s+cung|\s+mem)?|vien\s+sui|hon\s+dich\s+uong|dung\s+dich\s+uong|dung\s+dich\s+nho\s+(?:mat|mui|tai))(?![a-z0-9])\s*[:\-–]?)+\s*""",
    )

    // "<Label>: <digits>" lines such as "Tuổi: 42" or "Mã BN: 123456" are never drug names.
    private val LABELLED_NUMBER_LINE = Regex("""^[^\d:]{1,30}:\s*[\d\s./-]+$""")

    private val LEADING_LIST_PREFIX = Regex("""(?i)^\s*(?:rp/?\s*|\d+[.)]\s*|[-•*]\s*)+""")
    private val TRAILING_FORM_SUFFIX = Regex(
        """(?iu)(?:\s*[-:,/|]*\s*(?:vi[eêệ]n\s+n[eé]n(?:\s+bao(?:\s+phim|\s+đường)?)?|vi[eêệ]n\s+nang(?:\s+c[ứu]ng|\s+m[ềe]m)?|vi[eêệ]n\s+bao(?:\s+phim)?|vi[eêệ]n\s+[đd][ặa]t|vi[eêệ]n|tablets?|capsules?|caplets?|syrup|suspension|solution|(?:eye|ear|nasal)\s+drops|drops|nasal\s+spray|spray|(?:thu[ốo]c\s+)?nh[ỏo]\s+(?:m[ắa]t|m[ũu]i|tai)|(?:thu[ốo]c\s+)?x[ịi]t(?:\s+(?:m[ũu]i|h[ọo]ng))?|g[oó]i))+\s*$""",
    )

    // Container words in front of a drug on a pack ("Gói Smecta 3g", "Hộp Paracetamol 500mg"), matched on folded text.
    private val CONTAINER_PREFIX = Regex("""^(?:hop|vi|chai|lo|tuyp|goi)\s+""")

    // Numeric dose amounts in instructions, including fractions ("1/2 viên", "½ viên").
    // Whole, decimal, fractional and mixed amounts ("1 1/2"); a zero denominator is not an amount.
    private const val DOSE_AMOUNT = """(?:\d+\s+\d+\s*/\s*[1-9]\d*|\d+\s*/\s*[1-9]\d*|\d+(?:[.,]\d+)?|[½¼¾])"""
    private val TRAILING_PUNCTUATION = Regex("""[\s\-:,;/|()]+$""")
    private val LEADING_PUNCTUATION = Regex("""^[\s\-:,;/|]+""")

    // "Số lượng: 20 viên", "SL 20". Boxes and blisters are not dose units, and "1 viên/lần" or "500mg" is no pack count.
    private val SUPPLY_REGEX = Regex(
        """\b(?:so\s*luong|sl|qty|quantity)\s*[:.=]?\s*(\d{1,4})\b""" +
            """(?!\s*(?:(?:hop|vi|chai|lo|tuyp|mg|mcg|g|ml|lan|x)\b|[%×/]|[.,]\d|[a-z]+\s*/))""",
    )

    // A Vietnamese word, to repair "uống" when OCR misreads its accents ("Uông", "Uổng").
    private val WORD_REGEX = Regex("""\p{L}+""")

    private val DATE_REGEX = Regex("""\b\d{1,2}[./-]\d{1,2}[./-]\d{2,4}\b|\b\d{1,2}[./-]\d{4}\b""")
    private val PHONE_DIGIT_RUN = Regex("""(?:\+?\d[\d\s.\-()]{7,}\d)""")
    private val MULTI_SPACE = Regex("""\s+""")
    private val NON_ALPHANUMERIC = Regex("""[^a-z0-9]""")
    private val TRAILING_ML = Regex("""\d\s*ml$""")

    // Pack layout ("3 vỉ x 10 viên"), a leading part of the day ("Sáng ...") and Latin dosing codes, on folded text.
    private val BLISTER_COUNT_REGEX = Regex("""\b\d+\s*vi\s*[x×]\s*\d+\s*vien\b""")
    private val LEADING_DAY_PART = Regex("""^(?:sang|trua|chieu|toi)\b""")
    private val FREQ_LATIN_REGEX = Regex("""\b(?:qd|od|bid|tid|qid)\b""")

    // Administrative / packaging noise phrases (checked against accent-folded lowercase lines).
    private val ADMIN_NOISE_PHRASES = listOf(
        "nha thuoc",
        "hieu thuoc",
        "quay thuoc",
        "pharmacy",
        "don thuoc",
        "toa thuoc",
        "prescription",
        "benh vien",
        "phong kham",
        "trung tam y te",
        "hospital",
        "clinic",
        "bac si",
        "bs.",
        "bs:",
        "duoc si",
        "ds.",
        "benh nhan",
        "ho ten",
        "ho va ten",
        "chan doan",
        "dia chi",
        "so dk",
        "sdk",
        "so dang ky",
        "so lo",
        "lo sx",
        "nsx",
        "ngay sx",
        "ngay san xuat",
        "hsd",
        "han dung",
        "han su dung",
        "mfg",
        "exp",
        "lot",
        "batch",
        "gia ban",
        "thanh tien",
        "tong cong",
        "cong ty",
        "cty",
        "tnhh",
        "co phan",
        "san xuat tai",
        "made in",
        "bao quan",
        "de xa tam tay",
        "doc ky huong dan",
        "chi ban theo don",
        "thuoc ke don",
        "rx only",
        "khong dung qua lieu",
        "hotline",
        "dien thoai",
        "sdt",
        "tel:",
        "www.",
        "http",
        "tuoi",
        "gioi tinh",
        "nam sinh",
        "ngay sinh",
        "bhyt",
        "so the",
        "ma bn",
        "ma benh nhan",
        "ngay kham",
        "ngay ke",
        "ngay in",
        "gio in",
        "tai kham",
        "loi dan",
    )

    private val PACKAGING_LINE_PREFIXES = listOf(
        "hop ",
        "vi ",
        "chai ",
        "lo ",
        "tuyp ",
        "goi ",
        "box of ",
        "pack of ",
        "quy cach",
        "thanh phan",
        "chi dinh",
        "chong chi dinh",
    )

    private val DOSAGE_LINE_PREFIXES = listOf(
        "uong ",
        "ngay uong",
        "ngay ",
        "moi lan",
        "cach dung",
        "lieu dung",
        "huong dan",
        "sang ",
        "trua ",
        "chieu ",
        "toi ",
        "sau an",
        "truoc an",
        "take ",
        "dosage",
        "directions",
        "nho ",
        "xit ",
        "boi ",
    )

    private val CAPSULE_KEYWORDS = listOf("vien nang", "nang cung", "nang mem", "capsule", "capsules", "softgel")
    private val DROPS_KEYWORDS = listOf(
        "nho mat",
        "nho mui",
        "nho tai",
        "thuoc nho",
        "nho giot",
        "eye drops",
        "ear drops",
        "nasal drops",
        "ophthalmic",
    )
    private val OTHER_FORM_KEYWORDS = listOf(
        "thuoc boi",
        "kem boi",
        "thuoc mo",
        "ngoai da",
        "dung ngoai",
        "xit mui",
        "xit hong",
        "cream",
        "ointment",
        "nasal spray",
        "inhaler",
        // Suppositories / pessaries ("Viên đặt") are not swallowed tablets.
        "vien dat",
        "dat am dao",
        "dat hau mon",
        "suppository",
        "suppositories",
        "pessary",
    )

    // Sachets of powder or gel ("Gói Smecta 3g", "Uống 1 gói") have no dedicated form; checked after liquids. Folded
    // "goi" is also "gọi" ("gọi bác sĩ"), so it counts only at a line start, after a count or before a weight.
    private val SACHET_KEYWORDS = listOf("sachet", "sachets", "thuoc bot", "bot pha")
    private val SACHET_GOI = Regex("""(?m)(?:^|\d\s*)goi(?![a-z0-9])|\bgoi\s*\d+(?:[.,]\d+)?\s*(?:g|mg|gam)\b""")
    private val LIQUID_KEYWORDS = listOf(
        "siro",
        "syrup",
        "dung dich",
        "hon dich",
        "ong uong",
        "suspension",
        "solution",
        "elixir",
    )
    private val TABLET_KEYWORDS = listOf("vien nen", "vien bao", "tablet", "tablets", "caplet", "vien")

    private val FREQ_VI_REGEX = Regex("""\b([1-4])\s*lan\s*/\s*ngay\b|\bngay\s*(?:uong\s*)?([1-4])\s*lan\b|\b([1-4])x\s*/\s*ngay\b""")
    private val FREQ_EN_REGEX = Regex("""\b([1-4])\s*times?\s*(?:a|per)?\s*day\b|\b([1-4])\s*times?\s*daily\b""")

    // A day period written right before a clock time ("Chiều 2h", "Tối uống lúc 9h") or right after it ("7h30 tối").
    private val PERIOD_BEFORE_TIME = Regex("""(?<![a-z0-9])(sang|trua|chieu|toi|dem)\s*,?\s*(?:(?:uong|luc|vao)\s+)*$""")
    private val TIME_BEFORE_PERIOD = Regex("""\d{1,2}\s*(?:h|gio|:)\s*\d{0,2}\s*$""")
    private val PERIOD_AFTER_TIME = Regex("""^\s*(sang|trua|chieu|toi|dem)(?![a-z0-9])""")

    private data class ClockMatch(val start: Int, val end: Int, val hour: Int, val minute: Int)

    private val PERIOD_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\b(?:sang|morning)\b""") to "08:00",
        Regex("""\b(?:trua|noon|midday)\b""") to "12:00",
        Regex("""\b(?:chieu|afternoon)\b""") to "17:00",
        Regex("""\b(?:toi|dem|evening|night|bedtime|truoc khi ngu)\b""") to "20:00",
    )

    // Instruction patterns matched against folded text, mapped to their clean original substring spans.
    private val INSTRUCTION_PATTERNS: List<Regex> = listOf(
        Regex("""\bmoi lan\s+$DOSE_AMOUNT\s*(?:vien|goi|ong|ml|thia|muong|giot)\b"""),
        Regex("""\buong\s+$DOSE_AMOUNT\s*(?:vien|goi|ong|ml|thia|muong|giot)(?:\s*/\s*lan)?\b"""),
        Regex("""\btake\s+$DOSE_AMOUNT\s*(?:tablets?|capsules?|ml|drops?)\b"""),
        Regex("""\b(?:uong\s+)?sau(?:\s+bua)?\s+an(?:\s+\d+\s*(?:phut|gio|tieng|h))?\b"""),
        Regex("""\b(?:uong\s+)?truoc(?:\s+bua)?\s+an(?:\s+\d+\s*(?:phut|gio|tieng|h))?\b"""),
        Regex("""\b(?:cach(?:\s+nhau)?(?:\s+moi)?|moi)\s*\d{1,2}(?:\s*(?:h|gio|tieng)?\s*[-–]\s*\d{1,2})?\s*(?:h|gio|tieng)\b"""),
        Regex("""\bevery\s+\d{1,2}\s*(?:h|hrs?|hours?)\b"""),
        Regex("""\bq\d{1,2}h\b"""),
        Regex("""\bkhi\s+(?:sot|dau|can|ho|buon\s+non|non|kho\s+tho|tieu\s+chay|met)\b|\b(?:as\s+needed|prn)\b"""),
        Regex("""\bnho\s+(?:mat|mui|tai)(?:\s+\d+\s*giot)?\b"""),
        Regex("""\btrong\s+bua\s+an\b"""),
        Regex("""\b(?:uong\s+)?truoc\s+khi\s+ngu\b"""),
        Regex("""\b(?:take\s+)?(?:after|before)\s+meals?\b"""),
        Regex("""\b(?:take\s+)?with\s+food\b"""),
        Regex("""\bbefore\s+bedtime\b"""),
        Regex("""\b(?:ngay\s+(?:uong\s+)?)?[1-4]\s*lan(?:\s*/\s*ngay)?\b"""),
    )

    private val PURE_FORM_WORDS = setOf(
        "vien", "nen", "bao", "phim", "duong", "nang", "cung", "mem", "siro", "dung", "dich",
        "hon", "ong", "uong", "nho", "giot", "tablet", "tablets", "capsule", "capsules",
        "caplet", "syrup", "suspension", "solution", "usp", "bp", "ep", "oral",
        "thuoc", "mat", "mui", "tai", "drops", "eye", "ear", "nasal", "kem", "boi", "xit", "mo",
        "cream", "ointment", "rx", "spray", "dat", "suppository", "suppositories",
        "hop", "vi", "chai", "lo", "tuyp", "goi", "sachet", "sachets", "x",
    )

    private const val MINUTES_PER_DAY = 24 * 60

    private data class ParsedLine(
        val index: Int,
        val raw: String,
        val folded: String,
        val isAdminNoise: Boolean,
        val isPackagingNoise: Boolean,
        val isDosageLine: Boolean,
    )

    fun parse(rawText: String): ParsedMedLabel {
        val rawLines = boundInput(rawText)
            .lineSequence()
            .map { it.trim().replace(MULTI_SPACE, " ") }
            .filter { it.isNotEmpty() }
            .take(MAX_INPUT_LINES)
            .toList()
        if (rawLines.isEmpty()) return ParsedMedLabel()

        val lines = rawLines.mapIndexed { idx, line ->
            val folded = foldVietnamese(line)
            // "Rx Thuốc kê đơn Amoxicillin 500mg" is a drug line behind an Rx header: judge noise on what follows the
            // header. A line that is only the header keeps its own classification.
            val core = stripLeadingFormPrefix(LEADING_LIST_PREFIX.replace(line, "").trim())
            val adminNoise = if (core.isNotBlank() && core.length < line.length) {
                isAdminNoiseLine(core, foldVietnamese(core))
            } else {
                isAdminNoiseLine(line, folded)
            }
            ParsedLine(
                index = idx,
                raw = line,
                folded = folded,
                isAdminNoise = adminNoise,
                isPackagingNoise = isPackagingLine(folded),
                isDosageLine = isDosageLine(folded),
            )
        }

        val strength = extractStrength(lines)
        val (form, explicitFormMatched) = extractForm(lines)
        val doseTimes = extractDoseTimes(lines)
        val instructions = extractInstructions(lines)
        val name = extractName(lines)

        val confidence = computeConfidence(
            name = name,
            strength = strength,
            doseTimes = doseTimes,
            instructions = instructions,
            explicitFormMatched = explicitFormMatched,
        )

        return ParsedMedLabel(
            name = name,
            strength = strength,
            form = form,
            doseTimes = doseTimes,
            instructions = instructions,
            supplyUnits = extractSupplyUnits(lines),
            confidence = confidence,
        )
    }

    /** Keeps at most [MAX_INPUT_CHARS] characters, cutting at the last complete line when there is one. */
    private fun boundInput(rawText: String): String {
        if (rawText.length <= MAX_INPUT_CHARS) return rawText
        val head = rawText.substring(0, MAX_INPUT_CHARS)
        val lastBreak = head.lastIndexOf('\n')
        return if (lastBreak > 0) head.substring(0, lastBreak) else head
    }

    /** Caps a drug name at [MAX_NAME_LENGTH] characters, preferring to cut between words. */
    private fun capName(name: String): String {
        if (name.length <= MAX_NAME_LENGTH) return name
        val head = name.substring(0, MAX_NAME_LENGTH + 1)
        val lastSpace = head.lastIndexOf(' ')
        val cut = if (lastSpace >= MAX_NAME_LENGTH / 2) head.substring(0, lastSpace) else name.substring(0, MAX_NAME_LENGTH)
        return TRAILING_PUNCTUATION.replace(cut, "").trim()
    }

    /** Lower-cases and strips Vietnamese diacritics (including đ/Đ) using NFD normalization. */
    internal fun foldVietnamese(text: String): String =
        Normalizer.normalize(text.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)

    private fun isAdminNoiseLine(raw: String, folded: String): Boolean {
        if (ADMIN_NOISE_PHRASES.any { phrase -> containsPhrase(folded, phrase) }) return true
        if (PHONE_DIGIT_RUN.containsMatchIn(raw)) {
            val digits = raw.count(Char::isDigit)
            val letters = raw.count(Char::isLetter)
            if (digits >= 8 && letters <= 6) return true
        }
        val withoutDates = DATE_REGEX.replace(folded, "").replace(NON_ALPHANUMERIC, "")
        if (DATE_REGEX.containsMatchIn(folded) && withoutDates.length <= 4) return true
        return false
    }

    private fun isPackagingLine(folded: String): Boolean =
        PACKAGING_LINE_PREFIXES.any { folded.startsWith(it) } ||
            BLISTER_COUNT_REGEX.containsMatchIn(folded)

    private fun isDosageLine(folded: String): Boolean =
        DOSAGE_LINE_PREFIXES.any { folded.startsWith(it) } ||
            LEADING_DAY_PART.containsMatchIn(folded) ||
            FREQ_VI_REGEX.containsMatchIn(folded) ||
            FREQ_EN_REGEX.containsMatchIn(folded) ||
            INTERVAL_RANGE_REGEX.containsMatchIn(folded) ||
            INTERVAL_HOURS_REGEXES.any { it.containsMatchIn(folded) } ||
            FREQ_LATIN_REGEX.containsMatchIn(folded)

    private fun containsPhrase(folded: String, phrase: String): Boolean {
        if (phrase.endsWith(".") || phrase.endsWith(":") || phrase.endsWith(" ")) {
            return folded.contains(phrase)
        }
        val escaped = Regex.escape(phrase)
        return Regex("""(?<![a-z0-9])$escaped(?![a-z0-9])""").containsMatchIn(folded)
    }

    private fun extractStrength(lines: List<ParsedLine>): String {
        data class Candidate(
            val value: String,
            val score: Int,
            val lineIndex: Int,
        )

        val candidates = mutableListOf<Candidate>()
        for (line in lines) {
            if (line.isAdminNoise) continue
            for (match in STRENGTH_REGEX.findAll(line.raw)) {
                val value = match.value.trim().replace(MULTI_SPACE, " ")
                val lower = value.lowercase(Locale.ROOT)
                var score = 0
                if (lower.contains("/")) score += 50
                val isStandaloneMl = !lower.contains("/") && TRAILING_ML.containsMatchIn(lower)
                if (!isStandaloneMl) score += 30
                if (!line.isPackagingNoise) score += 20
                if (!line.isDosageLine) score += 15
                if (line.index <= 3) score += 5
                candidates += Candidate(value = value, score = score, lineIndex = line.index)
            }
        }

        if (candidates.isEmpty()) {
            // Fallback: inspect even admin lines only if nothing else had a strength.
            for (line in lines) {
                val first = STRENGTH_REGEX.find(line.raw)
                if (first != null) return first.value.trim().replace(MULTI_SPACE, " ")
            }
            return ""
        }

        return candidates
            .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.lineIndex })
            .first()
            .value
    }

    private fun extractForm(lines: List<ParsedLine>): Pair<String, Boolean> {
        val relevant = lines.filterNot { it.isAdminNoise }.joinToString("\n") { it.folded }
        val corpus = relevant.ifBlank { lines.joinToString("\n") { it.folded } }

        if (DROPS_KEYWORDS.any { containsPhrase(corpus, it) }) return "drops" to true
        if (OTHER_FORM_KEYWORDS.any { containsPhrase(corpus, it) }) return "other" to true
        if (CAPSULE_KEYWORDS.any { containsPhrase(corpus, it) }) return "capsule" to true
        if (LIQUID_KEYWORDS.any { containsPhrase(corpus, it) }) return "liquid" to true
        if (SACHET_GOI.containsMatchIn(corpus) || SACHET_KEYWORDS.any { containsPhrase(corpus, it) }) return "other" to true
        if (TABLET_KEYWORDS.any { containsPhrase(corpus, it) }) return "tablet" to true
        if (Regex("""\b\d+(?:[.,]\d+)?\s*ml\b|/\s*\d+(?:[.,]\d+)?\s*ml\b|\bml\b""").containsMatchIn(corpus)) {
            return "liquid" to true
        }
        return "tablet" to false
    }

    private fun extractDoseTimes(lines: List<ParsedLine>): List<String> {
        val scheduledLines = lines.mapNotNull { line ->
            val folded = if (line.isAdminNoise) dosageSentences(line.folded) else line.folded
            folded?.let(::scheduledPart)
        }
        val scheduled = scheduledLines.joinToString("\n")

        // 1. Explicit clock times first ("07:00", "8h30", "20h"), ignoring date-time stamps and hour durations, and
        // read in the day period written next to them ("chiều 2h" is 14:00).
        val explicit = linkedSetOf<Int>()
        for (line in scheduledLines) {
            val text = DATE_TIME_REGEX.replace(line, " ")
            explicit += clockTimesInLine(text)
        }
        if (explicit.isNotEmpty()) {
            // One start time plus a fixed interval ("Uống lúc 8h, cách 8h") spans the whole day from that start.
            val interval = if (explicit.size == 1) fixedIntervalHours(scheduled) else null
            val minutes = if (interval != null) {
                val start = explicit.first()
                (0 until 24 / interval).map { (start + it * interval * 60) % MINUTES_PER_DAY }
            } else {
                explicit.toList()
            }
            return minutes.sorted().take(8).map { String.format(Locale.ROOT, "%02d:%02d", it / 60, it % 60) }
        }

        // 2. Period keywords ("sáng", "trưa", "chiều", "tối").
        val periods = linkedSetOf<String>()
        for ((pattern, hhmm) in PERIOD_RULES) {
            if (pattern.containsMatchIn(scheduled)) {
                periods += hhmm
            }
        }
        if (periods.isNotEmpty()) {
            return periods.sorted()
        }

        // 3. Frequency ("2 lần/ngày", "BID", ...) or dosing interval ("cách 8h", "every 8 hours").
        val viFreq = FREQ_VI_REGEX.find(scheduled)?.let { m ->
            (1..3).firstNotNullOfOrNull { idx -> m.groupValues[idx].takeIf { it.isNotEmpty() }?.toIntOrNull() }
        }
        val enFreq = FREQ_EN_REGEX.find(scheduled)?.let { m ->
            (1..2).firstNotNullOfOrNull { idx -> m.groupValues[idx].takeIf { it.isNotEmpty() }?.toIntOrNull() }
        }
        val freq = viFreq ?: enFreq ?: when {
            Regex("""\bqid\b""").containsMatchIn(scheduled) -> 4
            Regex("""\btid\b""").containsMatchIn(scheduled) -> 3
            Regex("""\b(?:bid|twice\s+daily)\b""").containsMatchIn(scheduled) -> 2
            Regex("""\b(?:qd|od|once\s+daily)\b""").containsMatchIn(scheduled) -> 1
            else -> intervalFrequency(scheduled)
        }

        return when (freq) {
            1 -> listOf("08:00")
            2 -> listOf("08:00", "20:00")
            3 -> listOf("08:00", "13:00", "20:00")
            4 -> listOf("08:00", "12:00", "17:00", "21:00")
            else -> emptyList()
        }
    }

    /**
     * Clock times in one folded line as minutes after midnight. A day period word is used once: the time takes the
     * period written right before it unless an earlier time already took that word as its suffix ("8h sáng 2h chiều"),
     * otherwise the period right after it.
     */
    private fun clockTimesInLine(text: String): List<Int> {
        val matches = mutableListOf<ClockMatch>()
        for (m in COLON_TIME_REGEX.findAll(text)) {
            matches += ClockMatch(m.range.first, m.range.last + 1, m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        for (m in H_TIME_REGEX.findAll(text)) {
            val minutes = m.groupValues[2]
            if (minutes.isEmpty() && isHourDuration(text, m.range)) continue
            val hour = m.groupValues[1].toInt()
            // "2h sau ăn" and "1h30 sau ăn" are gaps after a meal, but "Chiều 2h sau ăn" is 14:00 taken after a meal.
            val mealGap = hour <= MAX_MEAL_GAP_HOURS &&
                MEAL_GAP_AFTER.containsMatchIn(text.substring(m.range.last + 1)) &&
                !hasOwnPeriodBefore(text, m.range.first)
            if (mealGap) continue
            matches += ClockMatch(m.range.first, m.range.last + 1, hour, minutes.toIntOrNull() ?: 0)
        }
        matches.sortBy { it.start }

        var consumedUpTo = 0
        return matches.map { match ->
            val prefix = PERIOD_BEFORE_TIME.find(text.substring(0, match.start))
                ?.takeIf { it.range.first >= consumedUpTo }
            val period = if (prefix != null) {
                prefix.groupValues[1]
            } else {
                PERIOD_AFTER_TIME.find(text.substring(match.end))?.let { suffix ->
                    consumedUpTo = match.end + suffix.range.last + 1
                    suffix.groupValues[1]
                }
            }
            consumedUpTo = maxOf(consumedUpTo, match.end)
            applyPeriod(match.hour, period) * 60 + match.minute
        }
    }

    /**
     * The part of a folded line that sets fixed reminders. An as-needed condition ("khi sốt") never does, whatever
     * times or periods it names: a sentence that opens with one ("Khi sốt trên 38 độ: sáng 8h, tối 8h") is dropped,
     * and one added after a comma ("Ngày 2 lần sáng tối, khi đau tăng liều") is cut off, keeping the fixed schedule
     * before it. A spacing alone before the comma ("Uống 1 viên mỗi 6 giờ, khi sốt") is how often the as-needed dose
     * may be taken, so that sentence is dropped too. Sentences end at "." or ";" followed by a space, so "1.5" and
     * "21.12.2026" stay whole.
     */
    private fun scheduledPart(folded: String): String? = SENTENCE_END.split(folded)
        .mapNotNull { sentence ->
            val prn = PRN_REGEX.find(sentence) ?: return@mapNotNull sentence
            val cut = sentence.lastIndexOf(',', prn.range.first)
            sentence.substring(0, cut.coerceAtLeast(0)).takeIf { cut > 0 && namesFixedTimes(it) }
        }
        .filter { it.isNotBlank() }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(". ")

    /** Whether [folded] names clock times or day periods, not counting the hours of a dosing interval. */
    private fun namesFixedTimes(folded: String): Boolean {
        val withoutIntervals = INTERVAL_HOURS_REGEXES.fold(DATE_TIME_REGEX.replace(folded, " ")) { text, regex ->
            regex.replace(text, " ")
        }
        return clockTimesInLine(withoutIntervals).isNotEmpty() ||
            PERIOD_RULES.any { (pattern, _) -> pattern.containsMatchIn(withoutIntervals) }
    }

    /**
     * The dosage sentences of a line judged administrative noise: "HSD 21.12.2026. Sáng 8h" still schedules 08:00,
     * while "Nhà thuốc ABC. Mở cửa 7h" and opening hours ("Sáng 7h - Tối 22h") schedule nothing.
     */
    private fun dosageSentences(folded: String): String? = SENTENCE_END.split(folded)
        .map { it.trim() }
        .filter { isDosageLine(it) && !isAdminNoiseLine(it, it) && !TIME_RANGE_REGEX.containsMatchIn(it) }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(". ")

    /** A day period right before [start] that is not the suffix of an earlier time ("8h sáng, 2h sau ăn"). */
    private fun hasOwnPeriodBefore(text: String, start: Int): Boolean {
        val prefix = PERIOD_BEFORE_TIME.find(text.substring(0, start)) ?: return false
        return !TIME_BEFORE_PERIOD.containsMatchIn(text.substring(0, prefix.range.first))
    }

    /** Moves a 12-hour reading into the afternoon or evening when the label says so ("tối 9h" is 21:00). */
    private fun applyPeriod(hour: Int, period: String?): Int = when (period) {
        "chieu" -> if (hour in 1..11) hour + 12 else hour
        // "12h đêm" and "tối 12h" are midnight.
        "toi" -> if (hour == 12) 0 else if (hour in 1..11) hour + 12 else hour
        "trua" -> if (hour in 1..5) hour + 12 else hour
        "dem" -> if (hour == 12) 0 else if (hour in 6..11) hour + 12 else hour
        else -> hour
    }

    /** A single fixed interval that divides the day ("cách 8h"), or null for ranges and other spacings. */
    private fun fixedIntervalHours(folded: String): Int? {
        if (INTERVAL_RANGE_REGEX.containsMatchIn(folded) || MIN_INTERVAL_REGEX.containsMatchIn(folded)) return null
        val hours = INTERVAL_HOURS_REGEXES.firstNotNullOfOrNull { regex ->
            regex.find(folded)?.groupValues?.get(1)?.toIntOrNull()
        } ?: return null
        return hours.takeIf { it in setOf(4, 6, 8, 12) }
    }

    private fun isHourDuration(foldedLine: String, range: IntRange): Boolean {
        val before = foldedLine.substring((range.first - DURATION_CUE_WINDOW).coerceAtLeast(0), range.first)
        if (DURATION_CUE_BEFORE.containsMatchIn(before)) return true
        val afterEnd = (range.last + 1 + DURATION_CUE_AFTER_WINDOW).coerceAtMost(foldedLine.length)
        return DURATION_CUE_AFTER.containsMatchIn(foldedLine.substring(range.last + 1, afterEnd))
    }

    /**
     * Doses per day implied by a fixed dosing interval. Ranges ("cách 4-6h") and intervals that do not divide a
     * waking day into supported reminder slots yield null, leaving times for the user to set.
     */
    private fun intervalFrequency(folded: String): Int? {
        if (INTERVAL_RANGE_REGEX.containsMatchIn(folded) || MIN_INTERVAL_REGEX.containsMatchIn(folded)) return null
        val hours = INTERVAL_HOURS_REGEXES.firstNotNullOfOrNull { regex ->
            regex.find(folded)?.groupValues?.get(1)?.toIntOrNull()
        } ?: return null
        return when (hours) {
            24 -> 1
            12 -> 2
            8 -> 3
            6 -> 4
            else -> null
        }
    }

    private fun extractInstructions(lines: List<ParsedLine>): String {
        val snippets = linkedSetOf<String>()
        val seenFolded = hashSetOf<String>()

        for (line in lines) {
            if (line.isAdminNoise) continue
            val foldedLine = line.folded
            val matchedInLine = INSTRUCTION_PATTERNS.any { it.containsMatchIn(foldedLine) }
            if (!matchedInLine) continue

            // Extract individual matched segments from the original accented line using folded-to-raw alignment.
            val rawParts = extractMatchedSubstrings(line.raw, foldedLine)
            for (part in rawParts) {
                val norm = foldVietnamese(part)
                if (norm.isNotBlank() && seenFolded.none { it.contains(norm) || norm.contains(it) }) {
                    seenFolded += norm
                    snippets += repairDrinkWord(part)
                }
            }
        }

        return snippets.joinToString(", ").take(160)
    }

    private fun extractSupplyUnits(lines: List<ParsedLine>): Int? =
        lines.firstNotNullOfOrNull { SUPPLY_REGEX.find(it.folded)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { n -> n > 0 } }

    /** In an instruction "uong" can only be "uống"; text printed without any accents is left as it is. */
    private fun repairDrinkWord(part: String): String {
        if (part.all { it.code < 128 }) return part
        return WORD_REGEX.replace(part) { match ->
            when {
                foldVietnamese(match.value) != "uong" -> match.value
                match.value.all(Char::isUpperCase) -> "UỐNG"
                match.value.first().isUpperCase() -> "Uống"
                else -> "uống"
            }
        }
    }

    /**
     * Maps match ranges found on NFD-folded text back to the original accented string so instructions preserve
     * Vietnamese diacritics cleanly.
     */
    private fun extractMatchedSubstrings(raw: String, folded: String): List<String> {
        val foldedChars = StringBuilder(raw.length)
        val rawIndexForFolded = IntArray(raw.length * 2 + 1)
        var outPos = 0
        for (i in raw.indices) {
            val ch = when (raw[i]) {
                'đ' -> "d"
                'Đ' -> "D"
                else -> Normalizer.normalize(raw[i].toString(), Normalizer.Form.NFD).replace(COMBINING_MARKS, "")
            }.lowercase(Locale.ROOT)
            for (c in ch) {
                if (outPos < rawIndexForFolded.size) {
                    rawIndexForFolded[outPos] = i
                }
                foldedChars.append(c)
                outPos++
            }
        }
        val mappedFolded = foldedChars.toString()
        val effectiveFolded = if (mappedFolded == folded) mappedFolded else folded

        val spans = mutableListOf<IntRange>()
        for (pattern in INSTRUCTION_PATTERNS) {
            for (m in pattern.findAll(effectiveFolded)) {
                spans += m.range
            }
        }
        if (spans.isEmpty()) return emptyList()

        // Sort by start then prefer longer span when overlapping.
        val sorted = spans.sortedWith(compareBy<IntRange> { it.first }.thenByDescending { it.last - it.first })
        // Spans separated only by whitespace belong to one phrase ("Mỗi 6h uống 1 viên khi sốt").
        val merged = mutableListOf<IntRange>()
        for (span in sorted) {
            val prev = merged.lastOrNull()
            val adjacent = prev != null && span.first > prev.last &&
                effectiveFolded.substring(prev.last + 1, span.first).isBlank()
            if (adjacent) {
                merged[merged.lastIndex] = prev!!.first..span.last
            } else if (prev == null || span.first > prev.last) {
                merged += span
            } else if (span.last > prev.last) {
                merged[merged.lastIndex] = prev.first..span.last
            }
        }

        return merged.mapNotNull { range ->
            val startRaw = if (range.first < outPos) rawIndexForFolded[range.first] else return@mapNotNull null
            val endRaw = if (range.last < outPos) rawIndexForFolded[range.last] else raw.lastIndex
            if (startRaw in raw.indices && endRaw in startRaw..raw.lastIndex) {
                raw.substring(startRaw, endRaw + 1).trim().trim(',', ';', '.', '-')
            } else {
                null
            }
        }.filter { it.isNotBlank() }
    }

    private fun extractName(lines: List<ParsedLine>): String {
        data class Candidate(
            val cleanedName: String,
            val score: Int,
            val index: Int,
        )

        val candidates = mutableListOf<Candidate>()
        for (line in lines) {
            if (line.isAdminNoise) continue
            // Packaging lines are noise unless a container word fronts "<name> <strength>" ("Gói Smecta 3g").
            val source = if (line.isPackagingNoise) packagedDrugText(line.raw) ?: continue else line.raw
            if (LABELLED_NUMBER_LINE.matches(source)) continue
            val hasStrength = STRENGTH_REGEX.containsMatchIn(source)
            // A dosage line still names the drug when it opens with "<name> <strength>", as in merged prescription
            // rows ("1. Amoxicillin 500mg - Ngày uống 2 lần"); otherwise it is instructions only.
            // A form phrase fronting a bare name ("Xịt mũi Avamys") also names the drug.
            if (line.isDosageLine && !(hasStrength && hasNameBeforeStrength(source)) && !isFormLedName(source)) continue
            val cleaned = cleanDrugName(source)
            if (cleaned.length < 2) continue

            val foldedCleaned = foldVietnamese(cleaned)
            val wordTokens = foldedCleaned.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            if (wordTokens.isEmpty()) continue
            // Skip lines that reduce to only generic form words ("Viên nén", "Capsules USP") or pure numbers.
            if (wordTokens.all { it in PURE_FORM_WORDS || it.all(Char::isDigit) }) continue
            val letterCount = cleaned.count(Char::isLetter)
            if (letterCount < 2) continue

            var score = 100
            if (hasStrength) score += 45
            if (LEADING_LIST_PREFIX.containsMatchIn(line.raw)) score += 20
            if (cleaned.length in 3..45) score += 20
            if (cleaned.length > 65) score -= 40
            // Slight preference for earlier prominent header lines after noise is stripped.
            score -= line.index * 5
            // Penalize lines that still contain dosage cues.
            if (INSTRUCTION_PATTERNS.any { it.containsMatchIn(foldedCleaned) }) score -= 35

            candidates += Candidate(cleanedName = cleaned, score = score, index = line.index)
        }

        return candidates
            .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.index })
            .firstOrNull()
            ?.cleanedName
            ?.let(::capName)
            .orEmpty()
    }

    /** "<container> <name> <strength>" with the container word removed, or null when no named drug follows it. */
    private fun packagedDrugText(rawLine: String): String? {
        val text = LEADING_LIST_PREFIX.replace(rawLine, "").trim()
        val stripped = stripFoldedPrefix(text, CONTAINER_PREFIX)
        if (stripped.isEmpty() || stripped.length == text.length) return null
        return stripped.takeIf { STRENGTH_REGEX.containsMatchIn(it) && hasNameBeforeStrength(it) }
    }

    /**
     * True for a form phrase followed by a bare drug name ("Xịt mũi Avamys", "Nhỏ mắt Systane"). The remainder must
     * read like a name: no dosing cue, no loose counts ("Xịt mũi mỗi bên 2 nhát"), and a capitalised first letter.
     */
    private fun isFormLedName(rawLine: String): Boolean {
        val text = LEADING_LIST_PREFIX.replace(rawLine, "").trim()
        val core = stripLeadingFormPrefix(text)
        if (core.isEmpty() || core.length == text.length) return false
        val foldedCore = foldVietnamese(core)
        if (isDosageLine("$foldedCore ")) return false
        if (INSTRUCTION_PATTERNS.any { it.containsMatchIn(foldedCore) }) return false
        if (core.any(Char::isDigit) && !STRENGTH_REGEX.containsMatchIn(core)) return false
        return core.firstOrNull(Char::isLetter)?.isUpperCase() == true
    }

    private fun hasNameBeforeStrength(rawLine: String): Boolean {
        val text = stripLeadingFormPrefix(LEADING_LIST_PREFIX.replace(rawLine, "").trim())
        val strengthMatch = STRENGTH_REGEX.find(text) ?: return false
        val before = text.substring(0, strengthMatch.range.first).trim()
        if (before.count(Char::isLetter) < 2) return false
        val foldedBefore = foldVietnamese(before)
        if (isDosageLine("$foldedBefore ")) return false
        if (INSTRUCTION_PATTERNS.any { it.containsMatchIn(foldedBefore) }) return false
        val tokens = foldedBefore.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        return tokens.isNotEmpty() && !tokens.all { it in PURE_FORM_WORDS || it.all(Char::isDigit) }
    }

    /** Removes leading dosage-form / Rx headers, mapping the folded match back onto the accented text. */
    private fun stripLeadingFormPrefix(text: String): String = stripFoldedPrefix(text, LEADING_FORM_PREFIX)

    /** Removes a [prefix] matched on folded text from the accented [text]. */
    private fun stripFoldedPrefix(text: String, prefix: Regex): String {
        val match = prefix.find(foldVietnamese(text)) ?: return text
        val foldedEnd = match.range.last + 1
        if (foldedEnd <= 0) return text
        // Folding never lengthens a prefix, so the first raw prefix whose folded length reaches the end is exact.
        for (rawEnd in 1..text.length) {
            if (foldVietnamese(text.substring(0, rawEnd)).length >= foldedEnd) {
                return text.substring(rawEnd).trim()
            }
        }
        return ""
    }

    private fun cleanDrugName(rawLine: String): String {
        var text = stripLeadingFormPrefix(LEADING_LIST_PREFIX.replace(rawLine, "").trim())
        // If a strength appears in the line, keep the drug name before the strength when non-empty;
        // otherwise strip all strength occurrences.
        val strengthMatch = STRENGTH_REGEX.find(text)
        if (strengthMatch != null) {
            val before = text.substring(0, strengthMatch.range.first).trim()
            text = if (before.count(Char::isLetter) >= 2) {
                before
            } else {
                STRENGTH_REGEX.replace(text, " ")
            }
        }
        text = TRAILING_FORM_SUFFIX.replace(text, "")
        text = LEADING_PUNCTUATION.replace(text, "")
        text = TRAILING_PUNCTUATION.replace(text, "")
        return text.replace(MULTI_SPACE, " ").trim()
    }

    private fun computeConfidence(
        name: String,
        strength: String,
        doseTimes: List<String>,
        instructions: String,
        explicitFormMatched: Boolean,
    ): Float {
        if (name.isBlank() && strength.isBlank() && doseTimes.isEmpty() && instructions.isBlank()) return 0f
        var score = 0f
        if (name.isNotBlank()) score += 0.45f
        if (strength.isNotBlank()) score += 0.25f
        if (doseTimes.isNotEmpty()) score += 0.15f
        if (instructions.isNotBlank()) score += 0.10f
        if (explicitFormMatched) score += 0.05f
        return score.coerceIn(0f, 1f)
    }
}
