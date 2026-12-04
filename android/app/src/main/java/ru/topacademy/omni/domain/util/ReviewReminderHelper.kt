package ru.topacademy.omni.domain.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ru.topacademy.omni.MainActivity
import ru.topacademy.omni.R
import ru.topacademy.omni.domain.model.ReviewStudent
import ru.topacademy.omni.domain.model.TaskQueue
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

object ReviewReminderHelper {

    private const val PREFS_NAME = "omni_notif_prefs"
    private const val KEY_ENABLED = "key_review_reminder_enabled"
    private const val KEY_LAST_NOTIFIED_MS = "key_last_review_notif_ms"
    private const val CHANNEL_ID = "omni_reviews_channel"
    private const val NOTIFICATION_ID = 2045
    private const val NOTIFY_COOLDOWN_MS = 12L * 60 * 60 * 1000 // 12 hours

    private val isoFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val ruFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    fun isEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        if (!enabled) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }

    fun countUrgentReviews(
        students: List<ReviewStudent>,
        today: LocalDate = LocalDate.now()
    ): Int {
        return students.count { student ->
            val due = parseDate(student.deadline) ?: return@count false
            val daysLeft = ChronoUnit.DAYS.between(today, due)
            daysLeft <= 3
        }
    }

    fun parseDate(raw: String): LocalDate? {
        val trimmed = raw.trim().take(10)
        if (trimmed.isEmpty()) return null
        return try {
            LocalDate.parse(trimmed, isoFormatter)
        } catch (_: Exception) {
            try {
                LocalDate.parse(trimmed, ruFormatter)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun maybeNotifyUrgentReviews(context: Context, taskQueue: TaskQueue) {
        if (!isEnabled(context)) return
        val urgentCount = countUrgentReviews(taskQueue.reviewStudents)
        if (urgentCount <= 0) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_LAST_NOTIFIED_MS, 0L)
        if (now - last < NOTIFY_COOLDOWN_MS) return

        ensureChannel(context)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val text = "До сдачи отзывов осталось 3 дня или менее (ожидают: $urgentCount)."
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Напоминание об отзывах Omni TOP")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            prefs.edit().putLong(KEY_LAST_NOTIFIED_MS, now).apply()
        } catch (_: SecurityException) {
            // Permission revoked
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Напоминания об отзывах",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Уведомления за 3 дня и менее до срока сдачи отзывов о студентах"
                }
                manager.createNotificationChannel(channel)
            }
        }
    }
}
