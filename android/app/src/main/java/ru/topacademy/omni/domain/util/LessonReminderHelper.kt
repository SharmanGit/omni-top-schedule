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
import ru.topacademy.omni.domain.model.Lesson
import java.time.LocalDate
import java.time.format.DateTimeFormatter

object LessonReminderHelper {

    private const val PREFS_NAME = "omni_notif_prefs"
    private const val KEY_ENABLED = "key_lesson_reminder_enabled"
    private const val KEY_NOTIFIED_ENTRIES = "key_notified_lesson_entries"
    private const val CHANNEL_ID = "omni_lesson_reminders_channel"
    private const val NOTIFICATION_ID_BASE = 3000

    private val isoFormatter = DateTimeFormatter.ISO_LOCAL_DATE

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
            cancelAllNotifications(context)
        }
    }

    fun wasNotified(context: Context, lessonId: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val entries = prefs.getStringSet(KEY_NOTIFIED_ENTRIES, emptySet()) ?: emptySet()
        return entries.any { it.substringBefore("|") == lessonId }
    }

    fun markNotified(context: Context, lessonId: String, date: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_NOTIFIED_ENTRIES, emptySet()) ?: emptySet()
        val cutoff = LocalDate.now().minusDays(2).format(isoFormatter)
        val updated = current
            .filter { entry ->
                val entryDate = entry.substringAfter("|", "")
                entryDate >= cutoff
            }
            .toMutableSet()
        updated.add("$lessonId|$date")
        prefs.edit().putStringSet(KEY_NOTIFIED_ENTRIES, updated).apply()
    }

    fun clearState(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_NOTIFIED_ENTRIES)
            .apply()
        cancelAllNotifications(context)
    }

    private fun cancelAllNotifications(context: Context) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                for (active in manager.activeNotifications) {
                    if (active.id in NOTIFICATION_ID_BASE..(NOTIFICATION_ID_BASE + 0x7FFF)) {
                        manager.cancel(active.id)
                    }
                }
            }
        } catch (_: Exception) {}
    }

    fun buildReminderText(
        lesson: Lesson,
        attendanceMissing: Boolean,
        homeworkMissing: Boolean
    ): Pair<String, String>? {
        if (!attendanceMissing && !homeworkMissing) return null

        val subject = lesson.subject.ifBlank { "Занятие" }
        val metaParts = buildList {
            if (lesson.group.isNotBlank()) add(lesson.group)
            if (lesson.startTime.isNotBlank() && lesson.endTime.isNotBlank()) {
                add("${lesson.startTime}–${lesson.endTime}")
            }
        }
        val metaSuffix = if (metaParts.isNotEmpty()) " (${metaParts.joinToString(", ")})" else ""

        val title = when {
            attendanceMissing && homeworkMissing -> "Не отмечена пара и не выдано ДЗ"
            attendanceMissing -> "Не отмечена пара в журнале"
            else -> "Не выдано домашнее задание"
        }

        val reason = when {
            attendanceMissing && homeworkMissing -> "не отмечена посещаемость и не выдано ДЗ"
            attendanceMissing -> "не отмечена посещаемость"
            else -> "не выдано ДЗ"
        }

        val body = "Пара «$subject»$metaSuffix завершилась 30 мин назад: $reason."
        return title to body
    }

    fun notifyLessonReminder(
        context: Context,
        lesson: Lesson,
        attendanceMissing: Boolean,
        homeworkMissing: Boolean
    ) {
        if (!isEnabled(context)) return
        if (wasNotified(context, lesson.id)) return

        val (title, body) = buildReminderText(lesson, attendanceMissing, homeworkMissing) ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val notificationId = NOTIFICATION_ID_BASE + (lesson.id.hashCode() and 0x7FFF)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
            markNotified(context, lesson.id, lesson.date)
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
                    "Напоминания о парах и ДЗ",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Уведомления через 30 минут после окончания пары, если не отмечена посещаемость или не выдано ДЗ"
                }
                manager.createNotificationChannel(channel)
            }
        }
    }
}
