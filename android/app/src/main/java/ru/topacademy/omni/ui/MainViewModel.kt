package ru.topacademy.omni.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.topacademy.omni.data.calendar.DeviceCalendar
import ru.topacademy.omni.data.parser.OmniScheduleParser
import ru.topacademy.omni.data.repository.OmniRepository
import ru.topacademy.omni.domain.model.Branch
import ru.topacademy.omni.domain.model.Lesson
import ru.topacademy.omni.domain.model.LessonJournal
import ru.topacademy.omni.domain.model.TaskQueue
import ru.topacademy.omni.domain.model.TeacherProfile
import ru.topacademy.omni.domain.model.WeekSchedule
import ru.topacademy.omni.domain.util.AppUpdateChecker
import ru.topacademy.omni.domain.util.AppUpdateInfo
import ru.topacademy.omni.domain.util.LessonBoundaryCalculator
import ru.topacademy.omni.domain.util.LessonReminderHelper
import ru.topacademy.omni.domain.util.ReviewReminderHelper
import ru.topacademy.omni.worker.LessonReminderScheduler
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

data class MainUiState(
    val isLoggedIn: Boolean = false,
    val isLoading: Boolean = false,
    val isSyncing: Boolean = false,
    val isOffline: Boolean = false,
    val isDarkTheme: Boolean = true,
    val loginError: String? = null,
    val selectedWeekOffset: Int = 0,
    val selectedDayOfWeek: Int = LocalDate.now().dayOfWeek.value, // 1..7
    val selectedBranchIds: Set<String> = emptySet(), // empty = All locations
    val profile: TeacherProfile? = null,
    val branches: List<Branch> = emptyList(),
    val weekSchedule: WeekSchedule = OmniScheduleParser.getInitialWeekSchedule(0),
    val taskQueue: TaskQueue = TaskQueue(),
    val selectedLessonDetails: Lesson? = null,
    val lessonJournal: LessonJournal? = null,
    val isJournalLoading: Boolean = false,
    val isJournalSaving: Boolean = false,
    val journalError: String? = null,
    val isTasksSheetOpen: Boolean = false,
    val isSourcesModalOpen: Boolean = false,
    val isProfileModalOpen: Boolean = false,
    val calendarSyncEnabled: Boolean = false,
    val selectedCalendarId: Long = -1L,
    val availableCalendars: List<DeviceCalendar> = emptyList(),
    val calendarSyncedCount: Int = 0,
    val isCalendarSyncing: Boolean = false,
    val calendarError: String? = null,
    val availableUpdate: AppUpdateInfo? = null,
    val reviewReminderEnabled: Boolean = true,
    val lessonReminderEnabled: Boolean = true,
    val nowMillis: Long = System.currentTimeMillis()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = OmniRepository(application)
    private val themePrefs = application.getSharedPreferences("omni_theme_pref", Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(
        MainUiState(
            isLoggedIn = repository.isLoggedIn(),
            isDarkTheme = themePrefs.getBoolean("key_is_dark", true),
            selectedDayOfWeek = LocalDate.now().dayOfWeek.value,
            reviewReminderEnabled = ReviewReminderHelper.isEnabled(application),
            lessonReminderEnabled = LessonReminderHelper.isEnabled(application)
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        observeData()
        checkForAppUpdateSilently()
        if (repository.isLoggedIn()) {
            viewModelScope.launch {
                try {
                    LessonReminderScheduler.scheduleFromDb(getApplication())
                } catch (_: Exception) {}
            }
            refresh()
        }
    }

    private fun checkForAppUpdateSilently() {
        viewModelScope.launch {
            val currentVersion = AppUpdateChecker.getCurrentVersionName(getApplication())
            val res = AppUpdateChecker.checkLatestRelease(currentVersion)
            val info = res.getOrNull()
            if (info != null) {
                _uiState.update { it.copy(availableUpdate = info) }
            }
        }
    }

    fun dismissUpdateBanner() {
        _uiState.update { it.copy(availableUpdate = null) }
    }

    fun setReviewReminderEnabled(enabled: Boolean) {
        ReviewReminderHelper.setEnabled(getApplication(), enabled)
        _uiState.update { it.copy(reviewReminderEnabled = enabled) }
        if (enabled) {
            ReviewReminderHelper.maybeNotifyUrgentReviews(getApplication(), _uiState.value.taskQueue)
        }
    }

    fun setLessonReminderEnabled(enabled: Boolean) {
        LessonReminderHelper.setEnabled(getApplication(), enabled)
        _uiState.update { it.copy(lessonReminderEnabled = enabled) }
        viewModelScope.launch {
            LessonReminderScheduler.scheduleFromDb(getApplication())
        }
    }

    fun onAppResumed() {
        val prevNow = Instant.ofEpochMilli(_uiState.value.nowMillis)
        val now = Instant.now()
        _uiState.update { it.copy(nowMillis = now.toEpochMilli()) }
        if (repository.isLoggedIn() && _uiState.value.selectedWeekOffset == 0) {
            val allLessons = _uiState.value.weekSchedule.days.flatMap { it.lessons }
            if (LessonBoundaryCalculator.hasLessonEndedBetween(allLessons, prevNow, now)) {
                triggerLessonEndSyncAndWidgetUpdate()
            }
            scheduleNextBoundaryUpdate(_uiState.value.weekSchedule)
        }
    }

    private var observeProfileJob: Job? = null
    private var observeBranchesJob: Job? = null
    private var observeTasksJob: Job? = null
    private var observeScheduleJob: Job? = null
    private var syncWeekJob: Job? = null
    private var syncTasksJob: Job? = null
    private var syncDayAttendanceJob: Job? = null
    private var openLessonDetailsJob: Job? = null
    private var boundaryUpdateJob: Job? = null
    private var boundarySyncJob: Job? = null

    private fun observeData() {
        observeProfileJob?.cancel()
        observeBranchesJob?.cancel()
        observeTasksJob?.cancel()

        observeProfileJob = viewModelScope.launch {
            repository.getTeacherProfile().collectLatest { prof ->
                _uiState.update { it.copy(profile = prof) }
            }
        }
        observeBranchesJob = viewModelScope.launch {
            repository.getBranches().collectLatest { brs ->
                _uiState.update { it.copy(branches = brs) }
            }
        }
        observeTasksJob = viewModelScope.launch {
            repository.getTaskQueue().collectLatest { tasks ->
                _uiState.update { it.copy(taskQueue = tasks) }
            }
        }
        observeScheduleForWeek(0)
    }

    private fun observeScheduleForWeek(weekOffset: Int) {
        observeScheduleJob?.cancel()
        observeScheduleJob = viewModelScope.launch {
            repository.getWeekSchedule(weekOffset).collectLatest { week ->
                if (_uiState.value.selectedWeekOffset == weekOffset) {
                    _uiState.update { it.copy(weekSchedule = week) }
                    if (weekOffset == 0) {
                        scheduleNextBoundaryUpdate(week)
                    } else {
                        boundaryUpdateJob?.cancel()
            boundarySyncJob?.cancel()
                    }
                }
            }
        }
    }

    fun setTheme(isDark: Boolean) {
        themePrefs.edit().putBoolean("key_is_dark", isDark).apply()
        _uiState.update { it.copy(isDarkTheme = isDark) }
    }

    fun toggleTheme() {
        setTheme(!_uiState.value.isDarkTheme)
    }

    fun selectWeek(offset: Int) {
        if (offset > 2) return
        val clamped = offset.coerceAtLeast(-8)
        if (clamped == _uiState.value.selectedWeekOffset && _uiState.value.weekSchedule.days.isNotEmpty()) return

        // Immediately update offset and prefill initial week structure
        val initialWeek = OmniScheduleParser.getInitialWeekSchedule(clamped)
        _uiState.update {
            it.copy(
                selectedWeekOffset = clamped,
                weekSchedule = initialWeek
            )
        }

        observeScheduleForWeek(clamped)
        syncWeek(clamped)
    }

    fun selectDay(dayOfWeek: Int) {
        _uiState.update { it.copy(selectedDayOfWeek = dayOfWeek) }
        syncDayAttendanceJob?.cancel()
        val weekOffset = _uiState.value.selectedWeekOffset
        syncDayAttendanceJob = viewModelScope.launch {
            repository.syncAttendanceForDay(dayOfWeek, weekOffset)
        }
    }

    fun openSourcesModal() {
        _uiState.update { it.copy(isSourcesModalOpen = true) }
    }

    fun closeSourcesModal() {
        _uiState.update { it.copy(isSourcesModalOpen = false) }
    }

    fun applySelectedBranches(branches: Set<String>) {
        _uiState.update { it.copy(selectedBranchIds = branches, isSourcesModalOpen = false) }
    }

    fun openProfileModal() {
        _uiState.update { it.copy(isProfileModalOpen = true) }
        refreshCalendarState()
    }

    fun refreshCalendarState() {
        viewModelScope.launch {
            val mgr = repository.calendarSyncManager
            val enabled = mgr.isEnabled()
            val calendars = mgr.getAvailableCalendars()
            val selectedId = if (enabled && mgr.hasCalendarPermission()) {
                mgr.ensureSelectedCalendar() ?: mgr.getSelectedCalendarId()
            } else {
                mgr.getSelectedCalendarId()
            }
            _uiState.update {
                it.copy(
                    calendarSyncEnabled = enabled,
                    availableCalendars = calendars,
                    selectedCalendarId = selectedId,
                    calendarSyncedCount = mgr.getLastSyncedCount(),
                    calendarError = null
                )
            }
        }
    }

    fun setCalendarSyncEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val mgr = repository.calendarSyncManager
            mgr.setEnabled(enabled)
            if (enabled) {
                _uiState.update { it.copy(calendarSyncEnabled = true, isCalendarSyncing = true, calendarError = null) }
                val calendars = mgr.getAvailableCalendars()
                val selectedId = mgr.ensureSelectedCalendar() ?: -1L
                // Also ensure next week is fetched so 2 weeks are synced to calendar
                repository.syncWeekSchedule(1, fetchAttendance = false)
                val res = repository.syncCalendarNow()
                _uiState.update {
                    it.copy(
                        availableCalendars = calendars,
                        selectedCalendarId = selectedId,
                        isCalendarSyncing = false,
                        calendarSyncedCount = res.getOrDefault(mgr.getLastSyncedCount()),
                        calendarError = res.exceptionOrNull()?.localizedMessage
                    )
                }
            } else {
                _uiState.update { it.copy(calendarSyncEnabled = false, isCalendarSyncing = true, calendarError = null) }
                repository.clearCalendar()
                _uiState.update {
                    it.copy(
                        isCalendarSyncing = false,
                        calendarSyncedCount = 0
                    )
                }
            }
        }
    }

    fun selectCalendar(calendarId: Long) {
        viewModelScope.launch {
            val mgr = repository.calendarSyncManager
            val prevId = mgr.getSelectedCalendarId()
            if (prevId != calendarId) {
                repository.clearCalendar()
                mgr.setSelectedCalendarId(calendarId)
                _uiState.update { it.copy(selectedCalendarId = calendarId, isCalendarSyncing = true, calendarError = null) }
                val res = repository.syncCalendarNow()
                _uiState.update {
                    it.copy(
                        isCalendarSyncing = false,
                        calendarSyncedCount = res.getOrDefault(mgr.getLastSyncedCount()),
                        calendarError = res.exceptionOrNull()?.localizedMessage
                    )
                }
            }
        }
    }

    fun syncCalendarNow() {
        viewModelScope.launch {
            _uiState.update { it.copy(isCalendarSyncing = true, calendarError = null) }
            val res = repository.syncCalendarNow()
            _uiState.update {
                it.copy(
                    isCalendarSyncing = false,
                    calendarSyncedCount = res.getOrDefault(repository.calendarSyncManager.getLastSyncedCount()),
                    calendarError = res.exceptionOrNull()?.localizedMessage
                )
            }
        }
    }

    fun closeProfileModal() {
        _uiState.update { it.copy(isProfileModalOpen = false) }
    }

    fun openLessonDetails(lesson: Lesson) {
        openLessonDetailsJob?.cancel()
        _uiState.update {
            it.copy(
                selectedLessonDetails = lesson,
                lessonJournal = null,
                isJournalLoading = true,
                journalError = null
            )
        }
        openLessonDetailsJob = viewModelScope.launch {
            val journalRes = repository.loadLessonJournal(lesson)
            val current = _uiState.value.selectedLessonDetails
            if (current?.id == lesson.id) {
                val journal = journalRes.getOrNull()
                val markedNow = current.isAttendanceMarked || (journal?.theme?.isNotBlank() == true)
                _uiState.update {
                    it.copy(
                        selectedLessonDetails = current.copy(isAttendanceMarked = markedNow),
                        lessonJournal = journal,
                        isJournalLoading = false,
                        journalError = journalRes.exceptionOrNull()?.localizedMessage
                    )
                }
            }
        }
    }

    fun selectJournalGroup(groupId: String) {
        val lesson = _uiState.value.selectedLessonDetails ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isJournalLoading = true, journalError = null) }
            val journalRes = repository.loadLessonJournal(lesson, groupId = groupId)
            _uiState.update {
                it.copy(
                    lessonJournal = journalRes.getOrNull() ?: it.lessonJournal,
                    isJournalLoading = false,
                    journalError = journalRes.exceptionOrNull()?.localizedMessage
                )
            }
        }
    }

    private fun isLessonEditableToday(lesson: Lesson): Boolean {
        val zone = ru.topacademy.omni.domain.util.BranchTimeZoneResolver.resolveZoneId(lesson.branchName)
        val todayIso = java.time.Instant.now().atZone(zone).toLocalDate()
            .format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)
        return lesson.date == todayIso
    }

    fun saveLessonTheme(theme: String) {
        val lesson = _uiState.value.selectedLessonDetails ?: return
        val journal = _uiState.value.lessonJournal ?: return
        if (!isLessonEditableToday(lesson)) {
            _uiState.update { it.copy(journalError = "Редактирование доступно только за текущий день") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isJournalSaving = true, journalError = null) }
            val res = repository.saveLessonTheme(lesson, journal, theme)
            if (res.isSuccess) {
                val updated = res.getOrThrow()
                _uiState.update {
                    it.copy(
                        isJournalSaving = false,
                        lessonJournal = updated,
                        selectedLessonDetails = it.selectedLessonDetails?.copy(isAttendanceMarked = true)
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isJournalSaving = false,
                        journalError = res.exceptionOrNull()?.localizedMessage ?: "Не удалось сохранить тему"
                    )
                }
            }
        }
    }

    fun setStudentAttendance(idStud: String, was: Int) {
        val lesson = _uiState.value.selectedLessonDetails ?: return
        val journal = _uiState.value.lessonJournal ?: return
        if (!isLessonEditableToday(lesson)) {
            _uiState.update { it.copy(journalError = "Редактирование доступно только за текущий день") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isJournalSaving = true, journalError = null) }
            val res = repository.setStudentAttendance(lesson, journal, idStud, was)
            _uiState.update {
                it.copy(
                    isJournalSaving = false,
                    lessonJournal = res.getOrNull() ?: it.lessonJournal,
                    journalError = res.exceptionOrNull()?.localizedMessage
                )
            }
        }
    }

    fun setAllStudentsPresent() {
        val lesson = _uiState.value.selectedLessonDetails ?: return
        val journal = _uiState.value.lessonJournal ?: return
        if (!isLessonEditableToday(lesson)) {
            _uiState.update { it.copy(journalError = "Редактирование доступно только за текущий день") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isJournalSaving = true, journalError = null) }
            val res = repository.setAllStudentsPresent(lesson, journal)
            _uiState.update {
                it.copy(
                    isJournalSaving = false,
                    lessonJournal = res.getOrNull() ?: it.lessonJournal,
                    journalError = res.exceptionOrNull()?.localizedMessage
                )
            }
        }
    }

    fun setStudentMark(idStud: String, type: Int, mark: String) {
        val lesson = _uiState.value.selectedLessonDetails ?: return
        val journal = _uiState.value.lessonJournal ?: return
        if (!isLessonEditableToday(lesson)) {
            _uiState.update { it.copy(journalError = "Редактирование доступно только за текущий день") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isJournalSaving = true, journalError = null) }
            val res = repository.setStudentMark(lesson, journal, idStud, type, mark)
            _uiState.update {
                it.copy(
                    isJournalSaving = false,
                    lessonJournal = res.getOrNull() ?: it.lessonJournal,
                    journalError = res.exceptionOrNull()?.localizedMessage
                )
            }
        }
    }

    fun setAllStudentsMaxMark(type: Int, maxMark: String) {
        val lesson = _uiState.value.selectedLessonDetails ?: return
        val journal = _uiState.value.lessonJournal ?: return
        if (!isLessonEditableToday(lesson)) {
            _uiState.update { it.copy(journalError = "Редактирование доступно только за текущий день") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isJournalSaving = true, journalError = null) }
            val res = repository.setAllStudentsMaxMark(lesson, journal, type, maxMark)
            _uiState.update {
                it.copy(
                    isJournalSaving = false,
                    lessonJournal = res.getOrNull() ?: it.lessonJournal,
                    journalError = res.exceptionOrNull()?.localizedMessage
                )
            }
        }
    }

    fun copyFromPreviousLesson() {
        val lesson = _uiState.value.selectedLessonDetails ?: return
        val journal = _uiState.value.lessonJournal ?: return
        if (!isLessonEditableToday(lesson)) {
            _uiState.update { it.copy(journalError = "Редактирование доступно только за текущий день") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isJournalSaving = true, journalError = null) }
            val res = repository.copyFromPreviousLesson(lesson, journal)
            if (res.isSuccess) {
                val updated = res.getOrThrow()
                _uiState.update {
                    it.copy(
                        isJournalSaving = false,
                        lessonJournal = updated,
                        selectedLessonDetails = it.selectedLessonDetails?.copy(
                            isAttendanceMarked = updated.theme.isNotBlank() || it.selectedLessonDetails?.isAttendanceMarked == true
                        )
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isJournalSaving = false,
                        journalError = res.exceptionOrNull()?.localizedMessage ?: "Не удалось скопировать с прошлой пары"
                    )
                }
            }
        }
    }

    fun toggleLessonAttendance(lessonId: String, isMarked: Boolean) {
        viewModelScope.launch {
            repository.toggleAttendance(lessonId, isMarked)
            val current = _uiState.value.selectedLessonDetails
            if (current?.id == lessonId) {
                _uiState.update { it.copy(selectedLessonDetails = current.copy(isAttendanceMarked = isMarked)) }
            }
        }
    }

    fun closeLessonDetails() {
        openLessonDetailsJob?.cancel()
        // Immediately wipe in-memory student journal data on close
        _uiState.update {
            it.copy(
                selectedLessonDetails = null,
                lessonJournal = null,
                isJournalLoading = false,
                isJournalSaving = false,
                journalError = null
            )
        }
    }

    fun openTasksSheet() {
        _uiState.update { it.copy(isTasksSheetOpen = true) }
    }

    fun closeTasksSheet() {
        _uiState.update { it.copy(isTasksSheetOpen = false) }
    }

    fun login(username: String, pass: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loginError = null) }
            val res = repository.login(username, pass)
            if (res.isSuccess) {
                _uiState.update {
                    it.copy(
                        isLoggedIn = true,
                        isLoading = false,
                        loginError = null
                    )
                }
                observeData()
            } else {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loginError = res.exceptionOrNull()?.localizedMessage ?: "Ошибка авторизации"
                    )
                }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.logout()
            observeProfileJob?.cancel()
            observeBranchesJob?.cancel()
            observeTasksJob?.cancel()
            observeScheduleJob?.cancel()
            syncWeekJob?.cancel()
            syncTasksJob?.cancel()
            syncDayAttendanceJob?.cancel()
            openLessonDetailsJob?.cancel()
            boundaryUpdateJob?.cancel()
            boundarySyncJob?.cancel()
            _uiState.update {
                MainUiState(
                    isLoggedIn = false,
                    isDarkTheme = _uiState.value.isDarkTheme,
                    availableUpdate = _uiState.value.availableUpdate,
                    reviewReminderEnabled = _uiState.value.reviewReminderEnabled,
                    lessonReminderEnabled = _uiState.value.lessonReminderEnabled
                )
            }
        }
    }

    fun refresh() {
        val currentWeek = _uiState.value.selectedWeekOffset
        syncWeek(currentWeek)
        syncTasks()
    }

    private fun syncWeek(weekOffset: Int) {
        syncWeekJob?.cancel()
        syncWeekJob = viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true) }
            val res = repository.syncWeekSchedule(weekOffset)
            _uiState.update { it.copy(isSyncing = false, isOffline = res.isFailure) }
            if (res.isSuccess && weekOffset == 0) {
                // Pre-cache next week silently for offline use
                repository.syncWeekSchedule(1, fetchAttendance = false)
            }
        }
    }

    private fun syncTasks() {
        syncTasksJob?.cancel()
        syncTasksJob = viewModelScope.launch {
            repository.syncTasks()
        }
    }

    private fun scheduleNextBoundaryUpdate(week: WeekSchedule) {
        boundaryUpdateJob?.cancel()
        if (week.weekOffset != 0 || !repository.isLoggedIn()) return

        val allLessons = week.days.flatMap { it.lessons }
        if (allLessons.isEmpty()) return

        boundaryUpdateJob = viewModelScope.launch {
            while (isActive) {
                val now = Instant.now()
                val nextBoundary = LessonBoundaryCalculator.nextTransitionInstant(allLessons, now) ?: break
                val delayMs = Duration.between(now, nextBoundary).toMillis().coerceAtLeast(100L)
                delay(delayMs)

                val after = Instant.now()
                _uiState.update { it.copy(nowMillis = after.toEpochMilli()) }

                val lessonEnded = LessonBoundaryCalculator.hasLessonEndedBetween(allLessons, now, after)
                if (lessonEnded) {
                    triggerLessonEndSyncAndWidgetUpdate()
                }
            }
        }
    }

    private fun triggerLessonEndSyncAndWidgetUpdate() {
        boundarySyncJob?.cancel()
        boundarySyncJob = viewModelScope.launch {
            try {
                repository.syncAttendanceForToday()
            } catch (_: Exception) {}
            repository.updateWidgets()
        }
    }
}
