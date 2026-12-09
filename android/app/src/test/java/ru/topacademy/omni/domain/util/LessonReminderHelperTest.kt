package ru.topacademy.omni.domain.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.topacademy.omni.domain.model.Lesson

class LessonReminderHelperTest {

    private fun makeLesson() = Lesson(
        id = "l1",
        date = "2026-11-25",
        dayOfWeek = 3,
        lentaNum = 1,
        startTime = "10:00",
        endTime = "11:20",
        subject = "Kotlin",
        room = "ауд. 4",
        group = "1311",
        branchId = "95",
        branchName = "Ярославль",
        branchCategory = "ACADEMY",
        branchColor = "#3B82F6",
        isAttendanceMarked = false
    )

    @Test
    fun `buildReminderText returns null when nothing is missing`() {
        assertNull(LessonReminderHelper.buildReminderText(makeLesson(), attendanceMissing = false, homeworkMissing = false))
    }

    @Test
    fun `buildReminderText formats attendance-only, homework-only, and combined messages`() {
        val attOnly = LessonReminderHelper.buildReminderText(makeLesson(), attendanceMissing = true, homeworkMissing = false)
        assertNotNull(attOnly)
        assertEquals("Не отмечена пара в журнале", attOnly!!.first)
        assertTrue(attOnly.second.contains("Kotlin"))
        assertTrue(attOnly.second.contains("не отмечена посещаемость"))

        val hwOnly = LessonReminderHelper.buildReminderText(makeLesson(), attendanceMissing = false, homeworkMissing = true)
        assertNotNull(hwOnly)
        assertEquals("Не выдано домашнее задание", hwOnly!!.first)
        assertTrue(hwOnly.second.contains("не выдано ДЗ"))

        val both = LessonReminderHelper.buildReminderText(makeLesson(), attendanceMissing = true, homeworkMissing = true)
        assertNotNull(both)
        assertEquals("Не отмечена пара и не выдано ДЗ", both!!.first)
        assertTrue(both.second.contains("не отмечена посещаемость и не выдано ДЗ"))
    }
}
