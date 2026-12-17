package vn.uit.healthos.feature.coach

import org.junit.Assert.assertEquals
import org.junit.Test

class EventKindClassifierTest {

    private fun kind(title: String?) = EventKindClassifier.classify(title)

    @Test fun classes_withAndWithoutDiacritics() {
        for (t in listOf("Học Android", "hoc nhom", "Lớp NT118", "lop sang", "Class NT118", "Lecture 5", "Thực hành lab 2")) {
            assertEquals(t, EventKind.CLASS, kind(t))
        }
    }

    @Test fun exams() {
        for (t in listOf("Thi cuối kỳ", "THI GIUA KY", "Midterm exam", "Final exam", "Kiểm tra 15 phút", "kiem tra")) {
            assertEquals(t, EventKind.EXAM, kind(t))
        }
    }

    @Test fun workouts() {
        for (t in listOf("Gym", "gym tối", "Chạy bộ", "Đá bóng", "da bong", "Yoga", "Tập thể dục", "Morning run")) {
            assertEquals(t, EventKind.WORKOUT, kind(t))
        }
    }

    @Test fun meetings() {
        for (t in listOf("Họp nhóm", "hop", "Team meeting", "Meet Lan", "Sync with ops", "Phỏng vấn", "Interview")) {
            assertEquals(t, EventKind.MEETING, kind(t))
        }
    }

    @Test fun unknownAndEmptyFallBackToOther() {
        assertEquals(EventKind.OTHER, kind("Sinh nhật Lan"))
        assertEquals(EventKind.OTHER, kind(""))
        assertEquals(EventKind.OTHER, kind("   "))
        assertEquals(EventKind.OTHER, kind(null))
    }

    @Test fun matchesWholeWordsOnly() {
        // "this" contains "thi", "chayote" contains "chay": neither is a keyword match.
        assertEquals(EventKind.OTHER, kind("this and that"))
        assertEquals(EventKind.OTHER, kind("chayote soup"))
    }

    @Test fun orderBreaksTies() {
        assertEquals(EventKind.MEETING, kind("Họp lớp"))
        assertEquals(EventKind.WORKOUT, kind("Lớp yoga"))
        assertEquals(EventKind.EXAM, kind("Thi lớp"))
    }
}
