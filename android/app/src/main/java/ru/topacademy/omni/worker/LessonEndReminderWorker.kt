package ru.topacademy.omni.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import ru.topacademy.omni.data.db.OmniDatabase
import ru.topacademy.omni.data.repository.OmniRepository
import ru.topacademy.omni.domain.util.LessonBoundaryCalculator
import ru.topacademy.omni.domain.util.LessonReminderHelper
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Runs 30 minutes after a lesson ends to check whether attendance was marked
 * and whether homework was issued. Sends a notification if either is missing.
 */
class LessonEndReminderWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val repository = OmniRepository(applicationContext)
        if (!repository.isLoggedIn() || !LessonReminderHelper.isEnabled(applicationContext)) {
            return Result.success()
        }

        val nowInstant = Instant.now()
        val minIso = LocalDate.now().minusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE)
        val lessons = try {
            OmniDatabase.getInstance(applicationContext)
                .lessonDao()
                .getUpcomingLessonsSync(minIso)
                .map { it.toDomain() }
        } catch (_: Exception) {
            emptyList()
        }

        val dueLessons = LessonBoundaryCalculator.findLessonsDueForReminder(
            lessons = lessons,
            nowInstant = nowInstant,
            delayMinutes = 30L,
            maxAgeHours = 6L
        )

        for (lesson in dueLessons) {
            if (LessonReminderHelper.wasNotified(applicationContext, lesson.id)) continue

            val statusRes = repository.checkLessonStatusForReminder(lesson)
            val isMarked: Boolean
            val hwIssued: Boolean?

            if (statusRes.isSuccess) {
                val check = statusRes.getOrThrow()
                isMarked = check.isAttendanceMarked
                hwIssued = check.isHomeworkIssued
            } else {
                isMarked = lesson.isAttendanceMarked
                hwIssued = null
            }

            val attendanceMissing = !isMarked
            val homeworkMissing = (hwIssued == false)

            if (attendanceMissing || homeworkMissing) {
                LessonReminderHelper.notifyLessonReminder(
                    context = applicationContext,
                    lesson = lesson,
                    attendanceMissing = attendanceMissing,
                    homeworkMissing = homeworkMissing
                )
            } else {
                LessonReminderHelper.markNotified(applicationContext, lesson.id, lesson.date)
            }
        }

        try {
            LessonReminderScheduler.scheduleFromDb(applicationContext, Instant.now())
        } catch (_: Exception) {}

        return Result.success()
    }
}
