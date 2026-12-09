package ru.topacademy.omni.worker

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import ru.topacademy.omni.data.db.OmniDatabase
import ru.topacademy.omni.domain.model.Lesson
import ru.topacademy.omni.domain.util.LessonBoundaryCalculator
import ru.topacademy.omni.domain.util.LessonReminderHelper
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

object LessonReminderScheduler {

    private const val WORK_LESSON_END_UPDATE = "omni_lesson_end_update"
    private const val WORK_LESSON_END_REMINDER = "omni_lesson_end_reminder"
    private const val REMINDER_DELAY_MINUTES = 30L

    private val isoFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    suspend fun scheduleFromDb(context: Context, nowInstant: Instant = Instant.now()) {
        val db = OmniDatabase.getInstance(context)
        val minIso = LocalDate.now().minusDays(1).format(isoFormatter)
        val lessons = try {
            db.lessonDao().getUpcomingLessonsSync(minIso).map { it.toDomain() }
        } catch (_: Exception) {
            emptyList()
        }
        scheduleNextLessonEnd(context, lessons, nowInstant)
        scheduleNextReminder(context, lessons, nowInstant)
    }

    fun scheduleNextLessonEnd(
        context: Context,
        lessons: List<Lesson>,
        nowInstant: Instant = Instant.now()
    ) {
        val workManager = WorkManager.getInstance(context)
        val nextEnd = LessonBoundaryCalculator.nextLessonEndInstant(lessons, nowInstant)
        if (nextEnd == null) {
            workManager.cancelUniqueWork(WORK_LESSON_END_UPDATE)
            return
        }

        val delayMs = Duration.between(nowInstant, nextEnd).toMillis().coerceAtLeast(500L)
        val request = OneTimeWorkRequestBuilder<LessonEndUpdateWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()

        workManager.enqueueUniqueWork(
            WORK_LESSON_END_UPDATE,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun scheduleNextReminder(
        context: Context,
        lessons: List<Lesson>,
        nowInstant: Instant = Instant.now()
    ) {
        val workManager = WorkManager.getInstance(context)
        if (!LessonReminderHelper.isEnabled(context)) {
            workManager.cancelUniqueWork(WORK_LESSON_END_REMINDER)
            return
        }

        val hasUnnotifiedDue = LessonBoundaryCalculator.findLessonsDueForReminder(
            lessons = lessons,
            nowInstant = nowInstant,
            delayMinutes = REMINDER_DELAY_MINUTES
        ).any { !LessonReminderHelper.wasNotified(context, it.id) }

        val delayMs = if (hasUnnotifiedDue) {
            500L
        } else {
            val nextReminder = LessonBoundaryCalculator.nextReminderInstant(
                lessons = lessons,
                nowInstant = nowInstant,
                delayMinutes = REMINDER_DELAY_MINUTES
            )
            if (nextReminder == null) {
                workManager.cancelUniqueWork(WORK_LESSON_END_REMINDER)
                return
            }
            Duration.between(nowInstant, nextReminder).toMillis().coerceAtLeast(500L)
        }

        val request = OneTimeWorkRequestBuilder<LessonEndReminderWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()

        workManager.enqueueUniqueWork(
            WORK_LESSON_END_REMINDER,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun cancelAll(context: Context) {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(WORK_LESSON_END_UPDATE)
        workManager.cancelUniqueWork(WORK_LESSON_END_REMINDER)
    }
}
