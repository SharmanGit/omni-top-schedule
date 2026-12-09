package ru.topacademy.omni.domain.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.topacademy.omni.domain.model.Lesson
import java.time.Instant

class LessonBoundaryCalculatorTest {

    private fun makeLesson(
        id: String,
        branchName: String = "Ярославль",
        date: String = "2026-11-25",
        startTime: String = "10:00",
        endTime: String = "11:20",
        marked: Boolean = false
    ) = Lesson(
        id = id,
        date = date,
        dayOfWeek = 3,
        lentaNum = 1,
        startTime = startTime,
        endTime = endTime,
        subject = "Kotlin",
        room = "ауд. 4",
        group = "1311",
        branchId = id,
        branchName = branchName,
        branchCategory = "ACADEMY",
        branchColor = "#3B82F6",
        isAttendanceMarked = marked
    )

    @Test
    fun `nextTransitionInstant returns start+1s before lesson and end+1s during lesson`() {
        // 10:00-11:20 Moscow (UTC+3) = 07:00-08:20 UTC
        val lesson = makeLesson(id = "1")
        val before = Instant.parse("2026-11-25T06:50:00Z")
        assertEquals(
            Instant.parse("2026-11-25T07:00:01Z"),
            LessonBoundaryCalculator.nextTransitionInstant(listOf(lesson), before)
        )

        val during = Instant.parse("2026-11-25T07:30:00Z")
        assertEquals(
            Instant.parse("2026-11-25T08:20:01Z"),
            LessonBoundaryCalculator.nextTransitionInstant(listOf(lesson), during)
        )

        // At exact endInstant, endInstant + 1s is still in the future
        val exactEnd = Instant.parse("2026-11-25T08:20:00Z")
        assertEquals(
            Instant.parse("2026-11-25T08:20:01Z"),
            LessonBoundaryCalculator.nextTransitionInstant(listOf(lesson), exactEnd)
        )

        val after = Instant.parse("2026-11-25T08:20:01Z")
        assertNull(LessonBoundaryCalculator.nextTransitionInstant(listOf(lesson), after))
    }

    @Test
    fun `nextLessonEndInstant picks earliest end across branches`() {
        // Barnaul (UTC+7): 10:00-11:20 = 03:00-04:20 UTC
        // Yaroslavl (UTC+3): 10:00-11:20 = 07:00-08:20 UTC
        val barnaul = makeLesson(id = "b", branchName = "Барнаул")
        val yaroslavl = makeLesson(id = "y", branchName = "Ярославль")

        val now = Instant.parse("2026-11-25T04:00:00Z")
        assertEquals(
            Instant.parse("2026-11-25T04:20:01Z"),
            LessonBoundaryCalculator.nextLessonEndInstant(listOf(yaroslavl, barnaul), now)
        )
    }

    @Test
    fun `nextReminderInstant adds 30 minutes to lesson end`() {
        // 10:00-11:20 Moscow (UTC+3) -> end = 08:20 UTC -> reminder = 08:50 UTC
        val lesson = makeLesson(id = "1")
        val now = Instant.parse("2026-11-25T08:25:00Z")
        assertEquals(
            Instant.parse("2026-11-25T08:50:00Z"),
            LessonBoundaryCalculator.nextReminderInstant(listOf(lesson), now, 30L)
        )
    }

    @Test
    fun `findLessonsDueForReminder respects 30m lower bound and 6h upper bound`() {
        // 10:00-11:20 Moscow (UTC+3) -> end = 08:20 UTC -> due window [08:50 UTC, 14:20 UTC]
        val lesson = makeLesson(id = "1")

        val tooEarly = Instant.parse("2026-11-25T08:49:59Z")
        assertEquals(0, LessonBoundaryCalculator.findLessonsDueForReminder(listOf(lesson), tooEarly).size)

        val exactDue = Instant.parse("2026-11-25T08:50:00Z")
        assertEquals(1, LessonBoundaryCalculator.findLessonsDueForReminder(listOf(lesson), exactDue).size)

        val withinWindow = Instant.parse("2026-11-25T10:00:00Z")
        assertEquals(1, LessonBoundaryCalculator.findLessonsDueForReminder(listOf(lesson), withinWindow).size)

        val tooOld = Instant.parse("2026-11-25T14:20:01Z")
        assertEquals(0, LessonBoundaryCalculator.findLessonsDueForReminder(listOf(lesson), tooOld).size)
    }

    @Test
    fun `hasLessonEndedBetween detects crossing end+1s even when beforeInstant is in (end, end+1s)`() {
        // 10:00-11:20 Moscow (UTC+3) -> end = 08:20:00Z, endTarget = 08:20:01Z
        val lesson = makeLesson(id = "1")

        // Before end -> after endTarget
        assertTrue(
            LessonBoundaryCalculator.hasLessonEndedBetween(
                listOf(lesson),
                Instant.parse("2026-11-25T08:19:50Z"),
                Instant.parse("2026-11-25T08:20:01Z")
            )
        )

        // Inside (end, end + 1s) -> after endTarget (previously missed!)
        assertTrue(
            LessonBoundaryCalculator.hasLessonEndedBetween(
                listOf(lesson),
                Instant.parse("2026-11-25T08:20:00.500Z"),
                Instant.parse("2026-11-25T08:20:01.005Z")
            )
        )

        // Already past endTarget before -> false
        assertFalse(
            LessonBoundaryCalculator.hasLessonEndedBetween(
                listOf(lesson),
                Instant.parse("2026-11-25T08:20:01Z"),
                Instant.parse("2026-11-25T08:25:00Z")
            )
        )

        // Still before endTarget after -> false
        assertFalse(
            LessonBoundaryCalculator.hasLessonEndedBetween(
                listOf(lesson),
                Instant.parse("2026-11-25T08:10:00Z"),
                Instant.parse("2026-11-25T08:20:00.500Z")
            )
        )
    }
}
