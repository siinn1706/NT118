package vn.uit.healthos.feature.coach

import java.text.Normalizer

/**
 * Sorts a calendar event into a coarse [EventKind] by whole-word keywords (Vietnamese with or without diacritics, and
 * English). The title is only read here and never returned. A wrong guess just falls back to [EventKind.OTHER] or a
 * neighbouring kind, which makes the nudge less specific but never harmful.
 */
object EventKindClassifier {

    /** Checked in this order, so "họp lớp" is a meeting and "lớp yoga" is a workout. */
    private val rules: List<Pair<EventKind, Set<String>>> = listOf(
        EventKind.EXAM to setOf("thi", "exam", "kiem tra", "quiz", "midterm", "final", "test"),
        EventKind.WORKOUT to setOf(
            "gym", "chay", "da bong", "yoga", "tap", "workout", "run", "swim", "boi", "cardio", "pilates", "cau long",
        ),
        EventKind.MEETING to setOf("hop", "meeting", "meet", "sync", "phong van", "interview", "standup"),
        EventKind.CLASS to setOf("hoc", "lop", "class", "lecture", "tiet", "lab", "seminar", "tutorial"),
    )

    fun classify(title: String?): EventKind {
        val words = tokenize(title)
        if (words.isEmpty()) return EventKind.OTHER
        val joined = " ${words.joinToString(" ")} "
        for ((kind, keywords) in rules) {
            if (keywords.any { joined.contains(" $it ") }) return kind
        }
        return EventKind.OTHER
    }

    /** Lower-cases, drops diacritics (including đ) and splits on anything that is not a letter or digit. */
    internal fun tokenize(title: String?): List<String> {
        if (title.isNullOrBlank()) return emptyList()
        val folded = Normalizer.normalize(title.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
        return folded.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
    }
}
