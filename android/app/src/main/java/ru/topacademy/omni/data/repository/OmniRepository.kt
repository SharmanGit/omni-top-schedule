package ru.topacademy.omni.data.repository

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import ru.topacademy.omni.BuildConfig
import ru.topacademy.omni.data.calendar.CalendarSyncManager
import ru.topacademy.omni.data.db.BranchEntity
import ru.topacademy.omni.data.db.LessonEntity
import ru.topacademy.omni.data.db.OmniDatabase
import ru.topacademy.omni.data.db.TaskQueueEntity
import ru.topacademy.omni.data.db.TeacherProfileEntity
import ru.topacademy.omni.data.network.OmniApiClient
import ru.topacademy.omni.data.network.OmniSessionManager
import ru.topacademy.omni.data.network.UserSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.topacademy.omni.data.parser.OmniScheduleParser
import ru.topacademy.omni.domain.model.Branch
import ru.topacademy.omni.domain.model.Lesson
import ru.topacademy.omni.domain.model.LessonJournal
import ru.topacademy.omni.domain.model.ReviewStudent
import ru.topacademy.omni.domain.model.TaskQueue
import ru.topacademy.omni.domain.model.TeacherProfile
import ru.topacademy.omni.domain.model.WeekSchedule
import ru.topacademy.omni.widget.ScheduleGlanceWidget
import androidx.glance.appwidget.updateAll
import java.time.format.DateTimeFormatter

class OmniRepository(private val context: Context) {

    private val db = OmniDatabase.getInstance(context)
    private val apiClient = OmniApiClient()
    private val sessionManager = OmniSessionManager(context)
    val calendarSyncManager = CalendarSyncManager(context)
    private val gson = Gson()
    private val isoFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    private object RepoLog {
        fun d(tag: String, msg: String) { if (BuildConfig.DEBUG) android.util.Log.d(tag, msg) }
        fun i(tag: String, msg: String) { if (BuildConfig.DEBUG) android.util.Log.i(tag, msg) }
        fun w(tag: String, msg: String) { if (BuildConfig.DEBUG) android.util.Log.w(tag, msg) }
        fun e(tag: String, msg: String) { if (BuildConfig.DEBUG) android.util.Log.e(tag, msg) }
    }

    fun isLoggedIn(): Boolean = sessionManager.isLoggedIn()

    suspend fun login(username: String, password: String): Result<Unit> {
        val result = apiClient.login(username, password)
        return if (result.isSuccess) {
            val session = result.getOrThrow()

            // 1. Completely clear all previous user data to prevent cross-account data leakage
            db.clearAllUserData()

            sessionManager.saveSession(session)
            sessionManager.saveCredentials(username, password)

            // Save profile & branches into Room
            val profileEntity = TeacherProfileEntity(
                id = 1,
                teacherId = session.username,
                name = session.teacherName,
                email = session.username
            )
            db.profileDao().insertProfile(profileEntity)

            val branchEntities = session.branches.map { b ->
                val category = OmniScheduleParser.classifyBranch(b.cityName)
                val color = OmniScheduleParser.getBranchColor(b.cityName, category)
                BranchEntity(b.cityId, b.cityName, category, color)
            }
            db.profileDao().insertBranches(branchEntities)

            // Initial sync of current week, next week (for offline), and tasks
            syncWeekSchedule(0)
            syncWeekSchedule(1, fetchAttendance = false)
            syncTasks()

            // Refresh home screen widgets immediately
            try {
                ru.topacademy.omni.widget.ScheduleGlanceWidget().updateAll(context)
            } catch (_: Exception) {}

            Result.success(Unit)
        } else {
            Result.failure(result.exceptionOrNull() ?: Exception("Ошибка входа"))
        }
    }

    private val reloginMutex = Mutex()

    suspend fun relogin(): Result<UserSession> = reloginMutex.withLock {
        val creds = sessionManager.getCredentials()
            ?: return@withLock Result.failure(Exception("Нет сохраненных учетных данных"))
        RepoLog.d("OmniRepo", "Starting implicit relogin for ${creds.first}...")
        val res = apiClient.login(creds.first, creds.second)
        if (res.isSuccess) {
            val session = res.getOrThrow()
            sessionManager.saveSession(session)
            val profileEntity = TeacherProfileEntity(
                id = 1,
                teacherId = session.username,
                name = session.teacherName,
                email = session.username
            )
            db.profileDao().insertProfile(profileEntity)
            RepoLog.i("OmniRepo", "Implicit relogin succeeded for ${session.teacherName}!")
            Result.success(session)
        } else {
            RepoLog.e("OmniRepo", "Implicit relogin failed: ${res.exceptionOrNull()?.message}")
            Result.failure(res.exceptionOrNull() ?: Exception("Не удалось обновить сессию"))
        }
    }

    private val sessionMutex = Mutex()

    private suspend fun ensureCityActive(targetCityId: String): Result<UserSession> = sessionMutex.withLock {
        var session = sessionManager.getSession() ?: relogin().getOrNull()
            ?: return@withLock Result.failure(Exception("Нет активной сессии"))

        val currentCity = apiClient.getActiveCityId(session.cookieStr)
        if (currentCity == targetCityId) {
            return@withLock Result.success(session)
        }

        RepoLog.i("OmniRepo", "Switching active city from $currentCity to $targetCityId...")
        var res = apiClient.switchCity(session.cookieStr, session.idLocalHash, targetCityId)
        if (res.isFailure && res.exceptionOrNull() is OmniApiClient.SessionExpiredException) {
            val refreshed = relogin().getOrNull()
            if (refreshed != null) {
                session = refreshed
                res = apiClient.switchCity(session.cookieStr, session.idLocalHash, targetCityId)
            }
        }

        if (res.isSuccess) {
            val newCookie = res.getOrThrow()
            val updated = session.copy(cookieStr = newCookie)
            sessionManager.saveSession(updated)
            Result.success(updated)
        } else {
            val err = res.exceptionOrNull() ?: Exception("Не удалось переключить филиал $targetCityId")
            RepoLog.w("OmniRepo", "Failed to switch city to $targetCityId: ${err.message}")
            Result.failure(err)
        }
    }

    suspend fun syncCalendarNow(): Result<Int> = calendarSyncManager.syncFromDb(db)

    suspend fun clearCalendar(): Result<Int> = calendarSyncManager.clearAll()

    suspend fun logout() {
        sessionManager.clearSession()
        sessionManager.clearCredentials()
        db.clearAllUserData()
        try {
            calendarSyncManager.onLogout()
        } catch (_: Exception) {}
        try {
            ru.topacademy.omni.widget.ScheduleGlanceWidget().updateAll(context)
        } catch (_: Exception) {}
    }

    fun getTeacherProfile(): Flow<TeacherProfile?> {
        return combine(db.profileDao().getProfile(), db.profileDao().getBranches()) { profile, branches ->
            if (profile != null) {
                TeacherProfile(
                    id = profile.teacherId.ifEmpty { profile.name },
                    name = profile.name,
                    email = profile.email,
                    branches = branches.map { it.toDomain() }
                )
            } else null
        }
    }

    fun getBranches(): Flow<List<Branch>> {
        return db.profileDao().getBranches().map { list -> list.map { it.toDomain() } }
    }

    fun getWeekSchedule(weekOffset: Int): Flow<WeekSchedule> {
        val dates = OmniScheduleParser.getWeekDates(weekOffset)
        val startDate = dates.first().format(isoFormatter)
        val endDate = dates.last().format(isoFormatter)

        return db.lessonDao().getLessonsForWeek(startDate, endDate).map { entities ->
            val lessons = entities.map { it.toDomain() }
            OmniScheduleParser.buildWeekSchedule(lessons, weekOffset)
        }
    }

    suspend fun syncWeekSchedule(weekOffset: Int, fetchAttendance: Boolean = true): Result<Unit> {
        val initialSession = sessionManager.getSession() ?: relogin().getOrNull()
            ?: return Result.failure(Exception("Нет активной сессии"))
        var currentSession = initialSession
        val dates = OmniScheduleParser.getWeekDates(weekOffset)
        val startDate = dates.first().format(isoFormatter)
        val endDate = dates.last().format(isoFormatter)

        val aggregatedLessons = mutableListOf<Lesson>()
        val branchesToQuery = if (currentSession.branches.isNotEmpty()) currentSession.branches else {
            listOf(ru.topacademy.omni.data.network.BranchSession(cityId = "95", cityName = "Барнаул", cookieStr = currentSession.cookieStr, idLocalHash = currentSession.idLocalHash))
        }

        RepoLog.d("OmniRepo", "syncWeekSchedule for week=$weekOffset across ${branchesToQuery.size} branches")

        var hasRelogged = false
        val succeededBranchIds = mutableSetOf<String>()
        val failedBranchIds = mutableSetOf<String>()
        var lastError: Throwable? = null

        // Fetch schedule for all branches associated with teacher
        for (branchSession in branchesToQuery) {
            val branch = Branch(
                cityId = branchSession.cityId,
                cityName = branchSession.cityName,
                category = OmniScheduleParser.classifyBranch(branchSession.cityName),
                colorHex = OmniScheduleParser.getBranchColor(branchSession.cityName, OmniScheduleParser.classifyBranch(branchSession.cityName))
            )

            val citySwitchRes = ensureCityActive(branch.cityId)
            if (citySwitchRes.isFailure) {
                lastError = citySwitchRes.exceptionOrNull()
                failedBranchIds.add(branch.cityId)
                RepoLog.e("OmniRepo", "Branch ${branch.cityName} city switch failed: ${lastError?.message}")
                continue
            }
            var activeSession = citySwitchRes.getOrThrow()

            var schedRes = apiClient.fetchSchedule(
                cookieStr = activeSession.cookieStr,
                idLocalHash = activeSession.idLocalHash,
                weekOffset = weekOffset
            )

            if (schedRes.isFailure && schedRes.exceptionOrNull() is OmniApiClient.SessionExpiredException && !hasRelogged) {
                RepoLog.w("OmniRepo", "Session expired during fetchSchedule. Triggering implicit relogin...")
                val refreshed = relogin().getOrNull()
                if (refreshed != null) {
                    hasRelogged = true
                    currentSession = refreshed
                    val retrySwitch = ensureCityActive(branch.cityId)
                    if (retrySwitch.isSuccess) {
                        activeSession = retrySwitch.getOrThrow()
                        schedRes = apiClient.fetchSchedule(
                            cookieStr = activeSession.cookieStr,
                            idLocalHash = activeSession.idLocalHash,
                            weekOffset = weekOffset
                        )
                    }
                }
            }

            if (schedRes.isSuccess) {
                val raw = schedRes.getOrThrow()
                val parsed = OmniScheduleParser.parseSchedule(raw, branch, weekOffset)
                RepoLog.d("OmniRepo", "Branch ${branch.cityName} returned ${parsed.size} lessons (raw length=${raw.length})")
                aggregatedLessons.addAll(parsed)
                succeededBranchIds.add(branch.cityId)
            } else {
                lastError = schedRes.exceptionOrNull()
                failedBranchIds.add(branch.cityId)
                RepoLog.e("OmniRepo", "Branch ${branch.cityName} failed: ${lastError?.message}")
            }
        }

        RepoLog.d("OmniRepo", "Total aggregated lessons: ${aggregatedLessons.size} (succeeded=${succeededBranchIds.size}, failed=${failedBranchIds.size})")

        // Never wipe cached Room schedule when offline or when all branches failed
        if (succeededBranchIds.isEmpty()) {
            RepoLog.w("OmniRepo", "All branches failed for week=$weekOffset; keeping existing cached schedule intact.")
            return Result.failure(lastError ?: Exception("Не удалось загрузить расписание"))
        }

        // Cache into Room: preserve attendance marks for current teacher's lessons if already known
        val existingLessons = try {
            db.lessonDao().getLessonsForWeekSync(startDate, endDate)
        } catch (_: Exception) {
            emptyList()
        }
        val existingMarkedKeys = existingLessons
            .filter { it.isAttendanceMarked }
            .map { "${it.date}_${it.lentaNum}_${it.branchId}" }
            .toSet()
        val existingMarkedIds = existingLessons
            .filter { it.isAttendanceMarked }
            .map { it.id }
            .toSet()

        val entities = aggregatedLessons.map { lesson ->
            val key = "${lesson.date}_${lesson.lentaNum}_${lesson.branchId}"
            val marked = existingMarkedIds.contains(lesson.id) ||
                    existingMarkedKeys.contains(key) ||
                    lesson.isAttendanceMarked
            LessonEntity.fromDomain(lesson.copy(isAttendanceMarked = marked))
        }

        // Clear only the branches that actually succeeded (or full week if all branches succeeded)
        if (failedBranchIds.isEmpty()) {
            db.lessonDao().clearWeek(startDate, endDate)
        } else {
            db.lessonDao().clearWeekForBranches(startDate, endDate, succeededBranchIds.toList())
        }
        if (entities.isNotEmpty()) {
            db.lessonDao().insertLessons(entities)
        }
        RepoLog.d("OmniRepo", "Saved ${entities.size} lessons to Room for $startDate..$endDate (preserved ${existingMarkedKeys.size} marked)")

        // Refresh widgets
        try {
            ru.topacademy.omni.widget.ScheduleGlanceWidget().updateAll(context)
        } catch (_: Exception) {}

        // Sync to device calendar if enabled
        if (weekOffset in 0..1 && calendarSyncManager.isEnabled()) {
            try {
                calendarSyncManager.syncFromDb(db)
            } catch (_: Exception) {}
        }

        if (fetchAttendance && weekOffset <= 0) {
            syncAttendanceForPastWeekLessons(weekOffset)
        }

        return Result.success(Unit)
    }

    fun getTaskQueue(): Flow<TaskQueue> {
        return db.taskDao().getTaskQueue().map { entity ->
            if (entity != null) {
                val type = object : TypeToken<List<ReviewStudent>>() {}.type
                val students: List<ReviewStudent> = try {
                    gson.fromJson(entity.rawStudentsJson, type) ?: emptyList()
                } catch (_: Exception) {
                    emptyList()
                }
                TaskQueue(
                    newHomeworkCount = entity.newHomeworkCount,
                    pendingReviewsCount = entity.pendingReviewsCount,
                    oldestHwWaitDays = entity.oldestHwWaitDays,
                    oldestReviewWaitDays = entity.oldestReviewWaitDays,
                    oldestHwWaitHours = entity.oldestHwWaitHours,
                    reviewStudents = students
                )
            } else {
                TaskQueue()
            }
        }
    }

    suspend fun syncTasks(): Result<Unit> {
        val initialSession = sessionManager.getSession() ?: relogin().getOrNull()
            ?: return Result.failure(Exception("Нет активной сессии"))
        var currentSession = initialSession
        val branchesToQuery = if (currentSession.branches.isNotEmpty()) currentSession.branches else {
            listOf(ru.topacademy.omni.data.network.BranchSession(cityId = "95", cityName = "Барнаул", cookieStr = currentSession.cookieStr, idLocalHash = currentSession.idLocalHash))
        }

        var totalHw = 0
        var totalReviews = 0
        var maxHwDays = 0
        var maxHwHours = 0
        var maxReviewDays = 0
        val allStudents = mutableListOf<ReviewStudent>()
        val seenStudentNames = mutableSetOf<String>()

        var hasRelogged = false
        var anyTasksSucceeded = false
        for (b in branchesToQuery) {
            val citySwitchRes = ensureCityActive(b.cityId)
            if (citySwitchRes.isFailure) continue
            var activeSession = citySwitchRes.getOrThrow()
            var tasksRes = apiClient.fetchTasks(activeSession.cookieStr, activeSession.idLocalHash)

            if (tasksRes.isFailure && tasksRes.exceptionOrNull() is OmniApiClient.SessionExpiredException && !hasRelogged) {
                RepoLog.w("OmniRepo", "Session expired during fetchTasks. Triggering implicit relogin...")
                val refreshed = relogin().getOrNull()
                if (refreshed != null) {
                    hasRelogged = true
                    currentSession = refreshed
                    val retrySwitch = ensureCityActive(b.cityId)
                    if (retrySwitch.isSuccess) {
                        activeSession = retrySwitch.getOrThrow()
                        tasksRes = apiClient.fetchTasks(activeSession.cookieStr, activeSession.idLocalHash)
                    }
                }
            }

            if (tasksRes.isSuccess) {
                anyTasksSucceeded = true
                val parsed = OmniScheduleParser.parseTasks(tasksRes.getOrThrow())
                totalHw += parsed.newHomeworkCount
                totalReviews += parsed.pendingReviewsCount
                if (parsed.oldestHwWaitDays > maxHwDays) maxHwDays = parsed.oldestHwWaitDays
                if (parsed.oldestHwWaitHours > maxHwHours) maxHwHours = parsed.oldestHwWaitHours
                if (parsed.oldestReviewWaitDays > maxReviewDays) maxReviewDays = parsed.oldestReviewWaitDays
                for (s in parsed.reviewStudents) {
                    if (seenStudentNames.add("${s.name}_${s.group}_${s.subject}")) {
                        allStudents.add(s)
                    }
                }
            }
        }

        if (!anyTasksSucceeded) {
            return Result.failure(Exception("Не удалось обновить очередь задач"))
        }

        val entity = TaskQueueEntity(
            id = 1,
            newHomeworkCount = totalHw,
            pendingReviewsCount = totalReviews,
            oldestHwWaitDays = maxHwDays,
            oldestReviewWaitDays = maxReviewDays,
            oldestHwWaitHours = maxHwHours,
            rawStudentsJson = gson.toJson(allStudents)
        )
        db.taskDao().insertTaskQueue(entity)
        RepoLog.d("OmniRepo", "Synced tasks across branches: $totalHw HW, $totalReviews reviews, ${allStudents.size} students")
        val queue = TaskQueue(
            newHomeworkCount = totalHw,
            pendingReviewsCount = totalReviews,
            oldestHwWaitDays = maxHwDays,
            oldestReviewWaitDays = maxReviewDays,
            oldestHwWaitHours = maxHwHours,
            reviewStudents = allStudents
        )
        ru.topacademy.omni.domain.util.ReviewReminderHelper.maybeNotifyUrgentReviews(context, queue)
        return Result.success(Unit)
    }

    suspend fun toggleAttendance(lessonId: String, isMarked: Boolean) {
        db.lessonDao().updateAttendanceStatus(lessonId, isMarked)
    }

    suspend fun checkLessonAttendance(lesson: Lesson): Boolean {
        // If already marked in DB, no need to re-query network
        if (lesson.isAttendanceMarked) {
            return true
        }

        val targetCity = lesson.branchId.ifEmpty { "430" }
        val sessionResult = ensureCityActive(targetCity)
        var activeSession = sessionResult.getOrNull() ?: sessionManager.getSession() ?: relogin().getOrNull()
            ?: return lesson.isAttendanceMarked

        RepoLog.i("OmniRepo", "Checking attendance for ${lesson.date} lenta=${lesson.lentaNum} group=${lesson.group} branch=${lesson.branchName} (city=$targetCity)")

        var res = apiClient.fetchPresents(
            cookieStr = activeSession.cookieStr,
            idLocalHash = activeSession.idLocalHash,
            lenta = lesson.lentaNum,
            group = lesson.group,
            date = lesson.date
        )

        if (res.isFailure && res.exceptionOrNull() is OmniApiClient.SessionExpiredException) {
            val refreshed = relogin().getOrNull()
            if (refreshed != null) {
                activeSession = ensureCityActive(targetCity).getOrNull() ?: refreshed
                res = apiClient.fetchPresents(
                    cookieStr = activeSession.cookieStr,
                    idLocalHash = activeSession.idLocalHash,
                    lenta = lesson.lentaNum,
                    group = lesson.group,
                    date = lesson.date
                )
            }
        }

        if (res.isSuccess) {
            val raw = res.getOrThrow()
            val parsedResult = OmniScheduleParser.parseAttendanceStatus(raw)
            if (parsedResult != null) {
                RepoLog.i("OmniRepo", "Lesson ${lesson.id} marked: $parsedResult (raw length=${raw.length})")
                db.lessonDao().updateAttendanceStatus(lesson.id, parsedResult)
                return parsedResult
            } else {
                RepoLog.d("OmniRepo", "Lesson ${lesson.id} inconclusive attendance response, retaining ${lesson.isAttendanceMarked}")
                return lesson.isAttendanceMarked
            }
        } else {
            RepoLog.w("OmniRepo", "fetchPresents failed for ${lesson.id}: ${res.exceptionOrNull()?.message}")
        }
        return lesson.isAttendanceMarked
    }

    suspend fun syncAttendanceForDay(dayOfWeek: Int, weekOffset: Int) {
        val weekDates = OmniScheduleParser.getWeekDates(weekOffset)
        if (dayOfWeek !in 1..7) return
        val targetDate = weekDates[dayOfWeek - 1].format(isoFormatter)
        val tomorrowIso = java.time.LocalDate.now().plusDays(1).format(isoFormatter)

        // Only skip strictly future days (tomorrow+); today may span multiple branch timezones
        if (targetDate > tomorrowIso) return

        val lessons = db.lessonDao().getLessonsForDateSync(targetDate)
        val nowInstant = java.time.Instant.now()

        RepoLog.i("OmniRepo", "syncAttendanceForDay: checking ${lessons.size} lessons on $targetDate (day=$dayOfWeek)")

        for (lEntity in lessons) {
            val lesson = lEntity.toDomain()
            val endInstant = ru.topacademy.omni.domain.util.BranchTimeZoneResolver.lessonEndInstant(lesson)
            val isPast = if (endInstant != null) {
                nowInstant.isAfter(endInstant)
            } else {
                targetDate < java.time.LocalDate.now().format(isoFormatter)
            }

            if (isPast) {
                checkLessonAttendance(lesson)
            }
        }
    }

    suspend fun syncAttendanceForPastWeekLessons(weekOffset: Int) {
        val weekDates = OmniScheduleParser.getWeekDates(weekOffset)
        val todayIso = java.time.LocalDate.now().format(isoFormatter)

        for (d in weekDates) {
            val dateStr = d.format(isoFormatter)
            if (dateStr <= todayIso) {
                syncAttendanceForDay(d.dayOfWeek.value, weekOffset)
            }
        }
    }

    suspend fun syncAttendanceForToday() {
        val todayDow = java.time.LocalDate.now().dayOfWeek.value
        syncAttendanceForDay(todayDow, 0)
    }

    // MARK: - Ephemeral In-Memory Lesson Journal (no student data stored on disk)

    private suspend fun withCitySessionRetry(
        branchId: String,
        call: suspend (UserSession) -> Result<String>
    ): Result<String> {
        val targetCity = branchId.ifEmpty { "430" }
        var session = ensureCityActive(targetCity).getOrElse { return Result.failure(it) }
        var res = call(session)
        if (res.isFailure && res.exceptionOrNull() is OmniApiClient.SessionExpiredException) {
            val refreshed = relogin().getOrNull() ?: return res
            session = ensureCityActive(targetCity).getOrDefault(refreshed)
            res = call(session)
        }
        return res
    }

    suspend fun loadLessonJournal(lesson: Lesson, groupId: String = ""): Result<LessonJournal> {
        var activeCookie = ""
        var activeHash = ""
        val res = withCitySessionRetry(lesson.branchId) { session ->
            activeCookie = session.cookieStr
            activeHash = session.idLocalHash
            apiClient.fetchPresents(
                cookieStr = session.cookieStr,
                idLocalHash = session.idLocalHash,
                lenta = lesson.lentaNum,
                group = lesson.group,
                date = lesson.date,
                groupId = groupId
            )
        }
        if (res.isFailure) {
            return Result.failure(res.exceptionOrNull() ?: Exception("Не удалось загрузить журнал"))
        }
        val journal = OmniScheduleParser.parseLessonJournal(res.getOrThrow())
            ?: return Result.failure(Exception("Список студентов для этой пары недоступен"))
        val marks = if (activeCookie.isNotEmpty()) {
            apiClient.fetchMarksSelects(activeCookie, activeHash).getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return Result.success(journal.copy(allowedMarks = marks))
    }

    suspend fun saveLessonTheme(
        lesson: Lesson,
        journal: LessonJournal,
        theme: String,
        teachType: Int = 0
    ): Result<LessonJournal> {
        val trimmedTheme = theme.trim()
        if (trimmedTheme.isEmpty()) {
            return Result.failure(Exception("Введите тему пары"))
        }
        val res = withCitySessionRetry(lesson.branchId) { session ->
            apiClient.saveLessonTheme(
                cookieStr = session.cookieStr,
                idLocalHash = session.idLocalHash,
                date = journal.curDate.ifEmpty { lesson.date },
                lenta = journal.curLenta.ifEmpty { lesson.lentaNum.toString() },
                group = journal.curGroup,
                theme = trimmedTheme,
                spec = journal.specId,
                source = journal.specSource,
                idBaseSpec = journal.idBaseSpec,
                publicWeekId = journal.publicWeekId,
                schedule = journal.curSchedule,
                scheduleType = journal.scheduleType,
                teachType = teachType
            )
        }
        if (res.isFailure) return Result.failure(res.exceptionOrNull() ?: Exception("Ошибка сохранения темы"))

        val parsed = MutationResponseParser.parse(
            rawResponse = res.getOrThrow(),
            requireExplicitSuccess = true,
            defaultErrorMessage = "Не удалось сохранить тему"
        )
        if (!parsed.isSuccess) {
            return Result.failure(Exception(parsed.errorMessage ?: "Не удалось сохранить тему"))
        }

        // Update in-memory idVizit values returned by Omni TOP so grades can be set immediately
        val visitMap = mutableMapOf<String, Long>()
        val visitsArr = parsed.json?.optJSONArray("visits_id")
        if (visitsArr != null) {
            for (i in 0 until visitsArr.length()) {
                val item = visitsArr.optJSONObject(i) ?: continue
                val idStud = item.optString("id_stud", "")
                val idVizit = item.optLong("id_vizit", 0L)
                if (idStud.isNotEmpty() && idVizit > 0L) {
                    visitMap[idStud] = idVizit
                }
            }
        }

        db.lessonDao().updateAttendanceStatus(lesson.id, true)
        val updatedStudents = journal.students.map { s ->
            val newId = visitMap[s.idStud]
            if (newId != null) s.copy(idVizit = newId) else s
        }
        if (updatedStudents.any { it.idVizit <= 0L }) {
            val reloaded = loadLessonJournal(lesson, groupId = journal.curGroup)
            if (reloaded.isSuccess) {
                val fresh = reloaded.getOrThrow()
                return Result.success(fresh.copy(theme = fresh.theme.ifBlank { trimmedTheme }))
            }
        }
        return Result.success(journal.copy(theme = trimmedTheme, students = updatedStudents))
    }

    suspend fun setStudentAttendance(
        lesson: Lesson,
        journal: LessonJournal,
        idStud: String,
        was: Int
    ): Result<LessonJournal> {
        val student = journal.students.firstOrNull { it.idStud == idStud }
            ?: return Result.failure(Exception("Студент не найден"))

        val res = withCitySessionRetry(lesson.branchId) { session ->
            apiClient.setStudentAttendance(
                cookieStr = session.cookieStr,
                idLocalHash = session.idLocalHash,
                was = was,
                idVizit = student.idVizit,
                idStud = student.idStud,
                idSchedule = journal.curSchedule,
                primaryTeach = journal.primaryTeach,
                theme = journal.theme
            )
        }
        if (res.isFailure) return Result.failure(res.exceptionOrNull() ?: Exception("Ошибка сохранения посещаемости"))

        val parsed = MutationResponseParser.parse(
            rawResponse = res.getOrThrow(),
            requireExplicitSuccess = false,
            defaultErrorMessage = "Ошибка сохранения посещаемости"
        )
        if (!parsed.isSuccess) {
            return Result.failure(Exception(parsed.errorMessage ?: "Ошибка сохранения посещаемости"))
        }

        val newVizitId = parsed.json?.optJSONObject("new_id_vizit")
            ?.optJSONObject(student.idStud)
            ?.optLong("id_vizit", 0L) ?: 0L

        val updatedStudents = journal.students.map { s ->
            if (s.idStud == idStud) {
                s.copy(
                    was = was,
                    idVizit = if (newVizitId > 0L) newVizitId else s.idVizit
                )
            } else s
        }
        if (updatedStudents.any { it.idVizit <= 0L }) {
            val reloaded = loadLessonJournal(lesson, groupId = journal.curGroup)
            if (reloaded.isSuccess) {
                val fresh = reloaded.getOrThrow()
                return Result.success(fresh.copy(theme = fresh.theme.ifBlank { journal.theme }))
            }
        }
        return Result.success(journal.copy(students = updatedStudents))
    }

    suspend fun setAllStudentsPresent(
        lesson: Lesson,
        journal: LessonJournal
    ): Result<LessonJournal> {
        val res = withCitySessionRetry(lesson.branchId) { session ->
            apiClient.setAllStudentsPresent(
                cookieStr = session.cookieStr,
                idLocalHash = session.idLocalHash,
                lenta = journal.curLenta.ifEmpty { lesson.lentaNum.toString() },
                group = journal.curGroup,
                date = journal.curDate.ifEmpty { lesson.date },
                schedule = journal.curSchedule
            )
        }
        if (res.isFailure) return Result.failure(res.exceptionOrNull() ?: Exception("Ошибка отметки всех"))
        val parsed = MutationResponseParser.parse(
            rawResponse = res.getOrThrow(),
            requireExplicitSuccess = false,
            defaultErrorMessage = "Ошибка отметки всех"
        )
        if (!parsed.isSuccess) {
            return Result.failure(Exception(parsed.errorMessage ?: "Ошибка отметки всех"))
        }
        return loadLessonJournal(lesson, groupId = journal.curGroup).map { fresh ->
            fresh.copy(theme = fresh.theme.ifBlank { journal.theme })
        }
    }

    suspend fun setStudentMark(
        lesson: Lesson,
        journal: LessonJournal,
        idStud: String,
        type: Int,
        mark: String
    ): Result<LessonJournal> {
        val student = journal.students.firstOrNull { it.idStud == idStud }
            ?: return Result.failure(Exception("Студент не найден"))
        if (student.idVizit < 1L) {
            return Result.failure(Exception("Сначала сохраните тему или отметьте посещаемость"))
        }

        val res = withCitySessionRetry(lesson.branchId) { session ->
            apiClient.setStudentMark(
                cookieStr = session.cookieStr,
                idLocalHash = session.idLocalHash,
                type = type,
                mark = mark,
                idVizit = student.idVizit
            )
        }
        if (res.isFailure) return Result.failure(res.exceptionOrNull() ?: Exception("Ошибка выставления оценки"))

        val parsed = MutationResponseParser.parse(
            rawResponse = res.getOrThrow(),
            requireExplicitSuccess = false,
            defaultErrorMessage = "Не удалось сохранить оценку"
        )
        if (!parsed.isSuccess) {
            return Result.failure(Exception(parsed.errorMessage ?: "Не удалось сохранить оценку"))
        }

        val normalized = if (mark == "-") "" else mark
        val updatedStudents = journal.students.map { s ->
            if (s.idStud == idStud) {
                if (type == 2) s.copy(mark2 = normalized) else s.copy(mark4 = normalized)
            } else s
        }
        return Result.success(journal.copy(students = updatedStudents))
    }
}

internal data class MutationResponse(
    val isSuccess: Boolean,
    val errorMessage: String? = null,
    val json: org.json.JSONObject? = null
)

internal object MutationResponseParser {

    fun parse(
        rawResponse: String,
        requireExplicitSuccess: Boolean,
        defaultErrorMessage: String
    ): MutationResponse {
        val trimmed = rawResponse.trim().trimStart('\uFEFF').trim()
        if (trimmed.isEmpty() || trimmed == "true" || trimmed == "1" || trimmed == "[]") {
            return MutationResponse(isSuccess = true)
        }
        if (trimmed == "false" || trimmed == "0") {
            return MutationResponse(isSuccess = false, errorMessage = defaultErrorMessage)
        }
        if (!trimmed.startsWith("{")) {
            return MutationResponse(isSuccess = false, errorMessage = defaultErrorMessage)
        }

        val json = try {
            val tokener = org.json.JSONTokener(trimmed)
            val value = tokener.nextValue()
            if (value is org.json.JSONObject && tokener.nextClean() == '\u0000') {
                value
            } else {
                return MutationResponse(isSuccess = false, errorMessage = defaultErrorMessage)
            }
        } catch (_: Exception) {
            return MutationResponse(isSuccess = false, errorMessage = defaultErrorMessage)
        }

        val errorMsg = extractError(json, defaultErrorMessage)
        if (errorMsg != null) {
            return MutationResponse(isSuccess = false, errorMessage = errorMsg, json = json)
        }

        val successFlag = optBooleanOrInt(json, "success")
        val themeSavedFlag = optBooleanOrInt(json, "theme_saved")

        val isOk = if (requireExplicitSuccess) {
            successFlag != false && (successFlag == true || themeSavedFlag == true)
        } else {
            successFlag != false
        }

        if (!isOk) {
            val msg = extractMessage(json) ?: defaultErrorMessage
            return MutationResponse(isSuccess = false, errorMessage = msg, json = json)
        }

        return MutationResponse(isSuccess = true, json = json)
    }

    private fun optBooleanOrInt(json: org.json.JSONObject, key: String): Boolean? {
        if (!json.has(key) || json.isNull(key)) return null
        return when (val v = json.opt(key)) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> when (v.trim().lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
            else -> null
        }
    }

    private fun extractMessage(json: org.json.JSONObject): String? {
        if (!json.has("message") || json.isNull("message")) return null
        val msg = json.optString("message", "").trim()
        return msg.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun extractError(json: org.json.JSONObject, defaultErrorMessage: String): String? {
        if (!json.has("error") || json.isNull("error")) return null
        val raw = json.opt("error") ?: return null
        return when (raw) {
            is Boolean -> if (raw) extractMessage(json) ?: defaultErrorMessage else null
            is Number -> if (raw.toInt() != 0) extractMessage(json) ?: defaultErrorMessage else null
            is String -> {
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true) ||
                    trimmed.equals("false", ignoreCase = true) || trimmed == "0"
                ) {
                    null
                } else {
                    trimmed
                }
            }
            is org.json.JSONArray -> {
                if (raw.length() == 0) {
                    null
                } else {
                    raw.optString(0, "").trim()
                        .takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                        ?: extractMessage(json) ?: defaultErrorMessage
                }
            }
            is org.json.JSONObject -> {
                if (raw.length() == 0) {
                    null
                } else {
                    var found: String? = null
                    val keys = raw.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        when (val v = raw.opt(k)) {
                            is org.json.JSONArray -> {
                                val first = v.optString(0, "").trim()
                                if (first.isNotEmpty() && !first.equals("null", ignoreCase = true)) {
                                    found = first
                                    break
                                }
                            }
                            is String -> {
                                val s = v.trim()
                                if (s.isNotEmpty() && !s.equals("null", ignoreCase = true)) {
                                    found = s
                                    break
                                }
                            }
                        }
                    }
                    found ?: extractMessage(json) ?: defaultErrorMessage
                }
            }
            else -> null
        }
    }
}
