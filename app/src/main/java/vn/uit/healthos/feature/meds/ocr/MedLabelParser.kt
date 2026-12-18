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
    // `%` is non-word so it cannot use a trailing `\b`; letter units keep `\b` so words like "gram" don't false-match.
    private val STRENGTH_REGEX = Regex(
        """(?i)\b\d+(?:[.,]\d+)?\s*(?:(?:mg|mcg|ug|µg|g|ml|iu|ui)\b|%)(?:\s*/\s*\d+(?:[.,]\d+)?\s*(?:mg|ml)\b)?""",
    )

    // Explicit 24-hour clock times: "07:00", "7:30", "20:00".
    private val COLON_TIME_REGEX = Regex("""(?<!\d)([01]?\d|2[0-3]):([0-5]\d)(?!\d)""")

    // Vietnamese "Xh" / "XhYY" clock times: "8h30", "20h", "7H15".
    private val H_TIME_REGEX = Regex("""(?i)(?<![a-z0-9])([01]?\d|2[0-3])\s*h(?:\s*([0-5]\d))?(?![a-z0-9])""")

    private val LEADING_LIST_PREFIX = Regex("""(?i)^\s*(?:rp/?\s*|\d+[.)]\s*|[-•*]\s*)+""")
    private val TRAILING_FORM_SUFFIX = Regex(
        """(?i)(?:\s*[-:,/|]*\s*(?:vi[eêệ]n\s+n[eé]n(?:\s+bao(?:\s+phim|\s+đường)?)?|vi[eêệ]n\s+nang(?:\s+c[ứu]ng|\s+m[ềe]m)?|vi[eêệ]n\s+bao(?:\s+phim)?|vi[eêệ]n|tablets?|capsules?|caplets?|syrup|suspension|solution))+\s*$""",
    )
    private val TRAILING_PUNCTUATION = Regex("""[\s\-:,;/|()]+$""")
    private val LEADING_PUNCTUATION = Regex("""^[\s\-:,;/|]+""")

    private val DATE_REGEX = Regex("""\b\d{1,2}[./-]\d{1,2}[./-]\d{2,4}\b|\b\d{1,2}[./-]\d{4}\b""")
    private val PHONE_DIGIT_RUN = Regex("""(?:\+?\d[\d\s.\-()]{7,}\d)""")
    private val MULTI_SPACE = Regex("""\s+""")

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
    )

    private val CAPSULE_KEYWORDS = listOf("vien nang", "nang cung", "nang mem", "capsule", "capsules", "softgel")
    private val LIQUID_KEYWORDS = listOf(
        "siro",
        "syrup",
        "dung dich",
        "hon dich",
        "ong uong",
        "nho giot",
        "suspension",
        "solution",
        "elixir",
    )
    private val TABLET_KEYWORDS = listOf("vien nen", "vien bao", "tablet", "tablets", "caplet", "vien")

    private val FREQ_VI_REGEX = Regex("""\b([1-4])\s*lan\s*/\s*ngay\b|\bngay\s*(?:uong\s*)?([1-4])\s*lan\b|\b([1-4])x\s*/\s*ngay\b""")
    private val FREQ_EN_REGEX = Regex("""\b([1-4])\s*times?\s*(?:a|per)?\s*day\b|\b([1-4])\s*times?\s*daily\b""")

    private val PERIOD_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\b(?:sang|morning)\b""") to "08:00",
        Regex("""\b(?:trua|noon|midday)\b""") to "12:00",
        Regex("""\b(?:chieu|afternoon)\b""") to "17:00",
        Regex("""\b(?:toi|dem|evening|night|bedtime|truoc khi ngu)\b""") to "20:00",
    )

    // Instruction patterns matched against folded text, mapped to their clean original substring spans.
    private val INSTRUCTION_PATTERNS: List<Regex> = listOf(
        Regex("""\bmoi lan\s+\d+(?:[.,]\d+)?\s*(?:vien|goi|ong|ml|thia|muong|giot)\b"""),
        Regex("""\buong\s+\d+(?:[.,]\d+)?\s*(?:vien|goi|ong|ml|thia|muong|giot)(?:\s*/\s*lan)?\b"""),
        Regex("""\btake\s+\d+(?:[.,]\d+)?\s*(?:tablets?|capsules?|ml|drops?)\b"""),
        Regex("""\b(?:uong\s+)?sau(?:\s+bua)?\s+an(?:\s+\d+\s*(?:phut|gio))?\b"""),
        Regex("""\b(?:uong\s+)?truoc(?:\s+bua)?\s+an(?:\s+\d+\s*(?:phut|gio))?\b"""),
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
    )

    private data class ParsedLine(
        val index: Int,
        val raw: String,
        val folded: String,
        val isAdminNoise: Boolean,
        val isPackagingNoise: Boolean,
        val isDosageLine: Boolean,
    )

    fun parse(rawText: String): ParsedMedLabel {
        val rawLines = rawText
            .lineSequence()
            .map { it.trim().replace(MULTI_SPACE, " ") }
            .filter { it.isNotEmpty() }
            .toList()
        if (rawLines.isEmpty()) return ParsedMedLabel()

        val lines = rawLines.mapIndexed { idx, line ->
            val folded = foldVietnamese(line)
            ParsedLine(
                index = idx,
                raw = line,
                folded = folded,
                isAdminNoise = isAdminNoiseLine(line, folded),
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
            confidence = confidence,
        )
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
        val withoutDates = DATE_REGEX.replace(folded, "").replace(Regex("""[^a-z0-9]"""), "")
        if (DATE_REGEX.containsMatchIn(folded) && withoutDates.length <= 4) return true
        return false
    }

    private fun isPackagingLine(folded: String): Boolean =
        PACKAGING_LINE_PREFIXES.any { folded.startsWith(it) } ||
            Regex("""\b\d+\s*vi\s*[x×]\s*\d+\s*vien\b""").containsMatchIn(folded)

    private fun isDosageLine(folded: String): Boolean =
        DOSAGE_LINE_PREFIXES.any { folded.startsWith(it) } ||
            Regex("""^(?:sang|trua|chieu|toi)\b""").containsMatchIn(folded) ||
            FREQ_VI_REGEX.containsMatchIn(folded) ||
            FREQ_EN_REGEX.containsMatchIn(folded) ||
            Regex("""\b(?:qd|od|bid|tid|qid)\b""").containsMatchIn(folded)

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
                val isStandaloneMl = !lower.contains("/") && Regex("""\d\s*ml$""").containsMatchIn(lower)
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

        if (CAPSULE_KEYWORDS.any { containsPhrase(corpus, it) }) return "capsule" to true
        if (LIQUID_KEYWORDS.any { containsPhrase(corpus, it) }) return "liquid" to true
        if (TABLET_KEYWORDS.any { containsPhrase(corpus, it) }) return "tablet" to true
        if (Regex("""\b\d+(?:[.,]\d+)?\s*ml\b|/\s*\d+(?:[.,]\d+)?\s*ml\b|\bml\b""").containsMatchIn(corpus)) {
            return "liquid" to true
        }
        return "tablet" to false
    }

    private fun extractDoseTimes(lines: List<ParsedLine>): List<String> {
        val nonNoise = lines.filterNot { it.isAdminNoise }
        val textForTimes = nonNoise.joinToString("\n") { it.raw }
        val foldedForTimes = nonNoise.joinToString("\n") { it.folded }

        // 1. Explicit clock times first ("07:00", "8h30", "20h").
        val explicit = linkedSetOf<String>()
        for (m in COLON_TIME_REGEX.findAll(textForTimes)) {
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            explicit += String.format(Locale.ROOT, "%02d:%02d", h, min)
        }
        for (m in H_TIME_REGEX.findAll(textForTimes)) {
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
            explicit += String.format(Locale.ROOT, "%02d:%02d", h, min)
        }
        if (explicit.isNotEmpty()) {
            return explicit.sorted().take(8)
        }

        // 2. Period keywords ("sáng", "trưa", "chiều", "tối").
        val periods = linkedSetOf<String>()
        for ((pattern, hhmm) in PERIOD_RULES) {
            if (pattern.containsMatchIn(foldedForTimes)) {
                periods += hhmm
            }
        }
        if (periods.isNotEmpty()) {
            return periods.sorted()
        }

        // 3. Frequency keywords ("1 lần/ngày", "2 lần/ngày", "3 lần/ngày", "QD", "BID", "TID", "QID").
        val viFreq = FREQ_VI_REGEX.find(foldedForTimes)?.let { m ->
            (1..3).firstNotNullOfOrNull { idx -> m.groupValues[idx].takeIf { it.isNotEmpty() }?.toIntOrNull() }
        }
        val enFreq = FREQ_EN_REGEX.find(foldedForTimes)?.let { m ->
            (1..2).firstNotNullOfOrNull { idx -> m.groupValues[idx].takeIf { it.isNotEmpty() }?.toIntOrNull() }
        }
        val freq = viFreq ?: enFreq ?: when {
            Regex("""\bqid\b""").containsMatchIn(foldedForTimes) -> 4
            Regex("""\btid\b""").containsMatchIn(foldedForTimes) -> 3
            Regex("""\b(?:bid|twice\s+daily)\b""").containsMatchIn(foldedForTimes) -> 2
            Regex("""\b(?:qd|od|once\s+daily)\b""").containsMatchIn(foldedForTimes) -> 1
            else -> null
        }

        return when (freq) {
            1 -> listOf("08:00")
            2 -> listOf("08:00", "20:00")
            3 -> listOf("08:00", "13:00", "20:00")
            4 -> listOf("08:00", "12:00", "17:00", "21:00")
            else -> emptyList()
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
                    snippets += part
                }
            }
        }

        return snippets.joinToString(", ").take(160)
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
        val merged = mutableListOf<IntRange>()
        for (span in sorted) {
            val prev = merged.lastOrNull()
            if (prev == null || span.first > prev.last) {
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
            if (line.isAdminNoise || line.isPackagingNoise || line.isDosageLine) continue
            val hasStrength = STRENGTH_REGEX.containsMatchIn(line.raw)
            val cleaned = cleanDrugName(line.raw)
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
            .orEmpty()
    }

    private fun cleanDrugName(rawLine: String): String {
        var text = LEADING_LIST_PREFIX.replace(rawLine, "").trim()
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
