package ru.topacademy.omni.worker

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import ru.topacademy.omni.data.repository.OmniRepository
import ru.topacademy.omni.widget.ScheduleGlanceWidget

/**
 * Runs at the exact end time of a lesson to:
 * 1. Refresh today's attendance status from the server (when online),
 * 2. Immediately update the home screen widget so the finished lesson is cleared,
 * 3. Chain-schedule the next lesson end update.
 */
class LessonEndUpdateWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val repository = OmniRepository(applicationContext)
        if (!repository.isLoggedIn()) {
            return Result.success()
        }

        try {
            repository.syncAttendanceForToday()
        } catch (_: Exception) {
            // Offline or transient network error; still update widget locally
        }

        try {
            ScheduleGlanceWidget().updateAll(applicationContext)
        } catch (_: Exception) {}

        try {
            LessonReminderScheduler.scheduleFromDb(applicationContext)
        } catch (_: Exception) {}

        return Result.success()
    }
}
