package ru.topacademy.omni.ui.screens

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.topacademy.omni.data.db.OmniDatabase
import ru.topacademy.omni.data.repository.OmniRepository
import ru.topacademy.omni.domain.model.Lesson
import ru.topacademy.omni.domain.model.LessonJournal
import ru.topacademy.omni.domain.model.LessonStatus
import ru.topacademy.omni.domain.util.BranchTimeZoneResolver
import ru.topacademy.omni.domain.util.LessonStateCalculator
import ru.topacademy.omni.ui.theme.OmniTheme
import java.time.Instant
import java.time.format.DateTimeFormatter

class LessonDialogActivity : ComponentActivity() {

    private fun isLessonEditableToday(lesson: Lesson): Boolean {
        val zone = BranchTimeZoneResolver.resolveZoneId(lesson.branchName)
        val todayIso = Instant.now().atZone(zone).toLocalDate()
            .format(DateTimeFormatter.ISO_LOCAL_DATE)
        return lesson.date == todayIso
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val lessonId = intent.getStringExtra("EXTRA_LESSON_ID") ?: run {
            finish()
            return
        }

        val isDark = getSharedPreferences("omni_theme_pref", Context.MODE_PRIVATE)
            .getBoolean("key_is_dark", true)

        setContent {
            OmniTheme(isDark = isDark) {
                val repository = remember { OmniRepository(applicationContext) }
                val scope = rememberCoroutineScope()
                var lessonState by remember { mutableStateOf<Lesson?>(null) }
                var statusState by remember { mutableStateOf(LessonStatus.SCHEDULED) }
                var journalState by remember { mutableStateOf<LessonJournal?>(null) }
                var isJournalLoading by remember { mutableStateOf(true) }
                var isJournalSaving by remember { mutableStateOf(false) }
                var journalError by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(lessonId) {
                    val db = OmniDatabase.getInstance(this@LessonDialogActivity)
                    val lessonEntity = withContext(Dispatchers.IO) {
                        db.lessonDao().getLessonByIdSync(lessonId)
                    }
                    if (lessonEntity != null) {
                        val lesson = lessonEntity.toDomain()
                        val todayLessons = withContext(Dispatchers.IO) {
                            db.lessonDao().getLessonsForDateSync(lesson.date).map { it.toDomain() }
                        }
                        lessonState = lesson
                        statusState = LessonStateCalculator.determineStatus(lesson, todayLessons)
                        if (repository.isLoggedIn()) {
                            isJournalLoading = true
                            val journalRes = repository.loadLessonJournal(lesson)
                            val loaded = journalRes.getOrNull()
                            journalState = loaded
                            if (loaded?.theme?.isNotBlank() == true) {
                                lessonState = lesson.copy(isAttendanceMarked = true)
                            }
                            journalError = journalRes.exceptionOrNull()?.localizedMessage
                            isJournalLoading = false
                        } else {
                            isJournalLoading = false
                        }
                    } else {
                        finish()
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Transparent)
                        .clickable { finish() },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    val currentLesson = lessonState
                    if (currentLesson != null) {
                        LessonDetailSheet(
                            lesson = currentLesson,
                            status = statusState,
                            journal = journalState,
                            isJournalLoading = isJournalLoading,
                            isJournalSaving = isJournalSaving,
                            journalError = journalError,
                            onSaveTheme = { theme ->
                                val journal = journalState ?: return@LessonDetailSheet
                                if (!isLessonEditableToday(currentLesson)) {
                                    journalError = "Редактирование доступно только за текущий день"
                                    return@LessonDetailSheet
                                }
                                scope.launch {
                                    isJournalSaving = true
                                    journalError = null
                                    val res = repository.saveLessonTheme(currentLesson, journal, theme)
                                    if (res.isSuccess) {
                                        journalState = res.getOrThrow()
                                        lessonState = currentLesson.copy(isAttendanceMarked = true)
                                    } else {
                                        journalError = res.exceptionOrNull()?.localizedMessage ?: "Не удалось сохранить тему"
                                    }
                                    isJournalSaving = false
                                }
                            },
                            onSelectGroup = { groupId ->
                                scope.launch {
                                    isJournalLoading = true
                                    journalError = null
                                    val res = repository.loadLessonJournal(currentLesson, groupId = groupId)
                                    journalState = res.getOrNull() ?: journalState
                                    journalError = res.exceptionOrNull()?.localizedMessage
                                    isJournalLoading = false
                                }
                            },
                            onSetAttendance = { idStud, was ->
                                val journal = journalState ?: return@LessonDetailSheet
                                if (!isLessonEditableToday(currentLesson)) {
                                    journalError = "Редактирование доступно только за текущий день"
                                    return@LessonDetailSheet
                                }
                                scope.launch {
                                    isJournalSaving = true
                                    journalError = null
                                    val res = repository.setStudentAttendance(currentLesson, journal, idStud, was)
                                    journalState = res.getOrNull() ?: journalState
                                    journalError = res.exceptionOrNull()?.localizedMessage
                                    isJournalSaving = false
                                }
                            },
                            onMarkAllPresent = {
                                val journal = journalState ?: return@LessonDetailSheet
                                if (!isLessonEditableToday(currentLesson)) {
                                    journalError = "Редактирование доступно только за текущий день"
                                    return@LessonDetailSheet
                                }
                                scope.launch {
                                    isJournalSaving = true
                                    journalError = null
                                    val res = repository.setAllStudentsPresent(currentLesson, journal)
                                    journalState = res.getOrNull() ?: journalState
                                    journalError = res.exceptionOrNull()?.localizedMessage
                                    isJournalSaving = false
                                }
                            },
                            onSetMark = { idStud, type, mark ->
                                val journal = journalState ?: return@LessonDetailSheet
                                if (!isLessonEditableToday(currentLesson)) {
                                    journalError = "Редактирование доступно только за текущий день"
                                    return@LessonDetailSheet
                                }
                                scope.launch {
                                    isJournalSaving = true
                                    journalError = null
                                    val res = repository.setStudentMark(currentLesson, journal, idStud, type, mark)
                                    journalState = res.getOrNull() ?: journalState
                                    journalError = res.exceptionOrNull()?.localizedMessage
                                    isJournalSaving = false
                                }
                            },
                            onDismiss = { finish() }
                        )
                    }
                }
            }
        }
    }
}
