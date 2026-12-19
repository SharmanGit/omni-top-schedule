package ru.topacademy.omni.data.parser

import org.json.JSONObject
import ru.topacademy.omni.domain.model.Branch
import ru.topacademy.omni.domain.model.DaySchedule
import ru.topacademy.omni.domain.model.JournalGroup
import ru.topacademy.omni.domain.model.Lesson
import ru.topacademy.omni.domain.model.LessonJournal
import ru.topacademy.omni.domain.model.ReviewStudent
import ru.topacademy.omni.domain.model.StudentJournalEntry
import ru.topacademy.omni.domain.model.TaskQueue
import ru.topacademy.omni.domain.model.WeekSchedule
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

object OmniScheduleParser {

    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val displayDateFormatter = DateTimeFormatter.ofPattern("dd.MM")

    fun getWeekDates(weekOffset: Int): List<LocalDate> {
        val now = LocalDate.now()
        val monday = now.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(weekOffset.toLong())
        return (0..6).map { monday.plusDays(it.toLong()) }
    }

    fun getWeekRangeLabel(weekOffset: Int): String {
        val dates = getWeekDates(weekOffset)
        val start = dates.first().format(displayDateFormatter)
        val end = dates.last().format(displayDateFormatter)
        return "$start – $end"
    }

    fun classifyBranch(cityName: String, idForm: String? = null): String {
        val lower = cityName.lowercase()
        return when {
            lower.contains("колледж") || idForm == "430" || idForm == "2" -> "COLLEGE"
            lower.contains("школа") || idForm == "607" -> "SCHOOL"
            lower.contains("онлайн") || lower.contains("online") -> "ONLINE"
            else -> "ACADEMY"
        }
    }

    fun getBranchColor(cityName: String, category: String): String {
        return when (category) {
            "COLLEGE" -> "#3b82f6" // blue
            "SCHOOL" -> "#10b981"  // emerald
            "ONLINE" -> "#8b5cf6"  // purple
            else -> "#f59e0b"      // amber / gold
        }
    }

    fun parseSchedule(
        rawJsonStr: String,
        branch: Branch,
        weekOffset: Int
    ): List<Lesson> {
        val lessons = mutableListOf<Lesson>()
        try {
            val root = JSONObject(rawJsonStr)
            val body = root.optJSONObject("body") ?: return emptyList()
            val weekDates = getWeekDates(weekOffset)

            val lentaKeys = body.keys()
            while (lentaKeys.hasNext()) {
                val lentaKey = lentaKeys.next()
                val dayObj = body.optJSONObject(lentaKey) ?: continue
                val dayKeys = dayObj.keys()

                while (dayKeys.hasNext()) {
                    val dayKey = dayKeys.next()
                    val lessonObj = dayObj.optJSONObject(dayKey) ?: continue

                    val weekdayNum = dayKey.toIntOrNull() ?: 1
                    if (weekdayNum !in 1..7) continue
                    val dateIso = weekDates[weekdayNum - 1].format(dateFormatter)

                    val lentaNum = lessonObj.optString("lenta", lentaKey).toIntOrNull() ?: 1
                    val rawSubject = cleanJsonString(lessonObj, "name_spec")
                    val eventName = cleanJsonString(lessonObj, "eventName")
                    val eventSubtypeName = cleanJsonString(lessonObj, "eventSubtypeName")
                    val eventTitle = when {
                        eventName.isNotEmpty() && eventSubtypeName.isNotEmpty() -> "$eventName / $eventSubtypeName"
                        eventName.isNotEmpty() -> eventName
                        eventSubtypeName.isNotEmpty() -> eventSubtypeName
                        else -> ""
                    }
                    val subject = when {
                        rawSubject.isNotEmpty() -> rawSubject
                        eventTitle.isNotEmpty() -> eventTitle
                        else -> "Занятие"
                    }

                    val group = cleanJsonString(lessonObj, "groups")
                    val room = cleanJsonString(lessonObj, "num_rooms")
                    val startTime = cleanJsonString(lessonObj, "l_start")
                    val endTime = cleanJsonString(lessonObj, "l_end")
                    val idForm = cleanJsonString(lessonObj, "id_form")

                    if (rawSubject.isNotEmpty() || eventTitle.isNotEmpty() || group.isNotEmpty() || (startTime.isNotEmpty() && room.isNotEmpty())) {
                        val category = classifyBranch(branch.cityName, idForm)
                        val color = branch.colorHex.ifEmpty { getBranchColor(branch.cityName, category) }

                        val roomDisplay = if (room.isNotEmpty() && !room.startsWith("ауд", ignoreCase = true)) {
                            "ауд. $room"
                        } else room

                        lessons.add(
                            Lesson(
                                id = "${dateIso}_${lentaNum}_${branch.cityId}_${group}_${subject.hashCode()}",
                                date = dateIso,
                                dayOfWeek = weekdayNum,
                                lentaNum = lentaNum,
                                startTime = startTime,
                                endTime = endTime,
                                subject = subject,
                                room = roomDisplay,
                                group = group,
                                branchId = branch.cityId,
                                branchName = branch.cityName,
                                branchCategory = category,
                                branchColor = color
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
            // parsing error or empty json
        }
        return lessons
    }

    fun buildWeekSchedule(
        allLessons: List<Lesson>,
        weekOffset: Int
    ): WeekSchedule {
        val weekDates = getWeekDates(weekOffset)
        val days = (1..7).map { weekdayNum ->
            val dateIso = weekDates[weekdayNum - 1].format(dateFormatter)
            val dayLessons = allLessons
                .filter { it.date == dateIso }
                .sortedWith(compareBy({ it.lentaNum }, { it.startTime }))
            DaySchedule(
                date = dateIso,
                dayOfWeek = weekdayNum,
                lessons = dayLessons
            )
        }
        return WeekSchedule(
            weekOffset = weekOffset,
            weekRangeLabel = getWeekRangeLabel(weekOffset),
            days = days
        )
    }

    fun getInitialWeekSchedule(weekOffset: Int): WeekSchedule {
        val weekDates = getWeekDates(weekOffset)
        val days = (1..7).map { weekdayNum ->
            DaySchedule(
                date = weekDates[weekdayNum - 1].format(dateFormatter),
                dayOfWeek = weekdayNum,
                lessons = emptyList()
            )
        }
        return WeekSchedule(
            weekOffset = weekOffset,
            weekRangeLabel = getWeekRangeLabel(weekOffset),
            days = days
        )
    }

    fun parseTasks(rawJsonStr: String): TaskQueue {
        return try {
            val root = JSONObject(rawJsonStr)
            val dzStud = root.optJSONObject("dzStud")
            val reviewsStud = root.optJSONObject("reviewsStud")

            val newHw = dzStud?.optInt("new_home_work", 0) ?: 0
            val pb = dzStud?.optJSONObject("progress_bar")
            val factHours = pb?.optInt("factHours", 0) ?: 0
            val factDays = pb?.optInt("factDays", 0) ?: 0

            // In Omni TOP, factDays often mirrors factHours (e.g. 3 hours -> factDays = 3).
            // Real waiting days is factHours / 24 when >= 24.
            val actualHwDays = if (factHours >= 24) factHours / 24 else 0
            val actualHwHours = if (factHours in 1..23) factHours else if (factDays in 1..23 && factHours == 0) factDays else 0

            val countReviews = reviewsStud?.optInt("count_students", 0) ?: 0
            val reviewDays = reviewsStud?.optJSONObject("progress_bar")?.optInt("factDays", 0) ?: 0

            val studentsList = mutableListOf<ReviewStudent>()
            val studentsArr = reviewsStud?.optJSONArray("students_list")
            if (studentsArr != null) {
                for (i in 0 until studentsArr.length()) {
                    val s = studentsArr.optJSONObject(i) ?: continue
                    val name = cleanJsonString(s, "fio_stud").ifEmpty { cleanJsonString(s, "fio_student") }.ifEmpty { cleanJsonString(s, "name") }.ifEmpty { "Студент" }
                    val group = cleanJsonString(s, "name_tgroups").ifEmpty { cleanJsonString(s, "group_name") }.ifEmpty { cleanJsonString(s, "group") }
                    val subject = cleanJsonString(s, "name_spec").ifEmpty { cleanJsonString(s, "spec_name") }.ifEmpty { cleanJsonString(s, "subject") }
                    val deadline = cleanJsonString(s, "due_date").ifEmpty { cleanJsonString(s, "date_limit") }.ifEmpty { cleanJsonString(s, "date_vizit") }
                    studentsList.add(ReviewStudent(name = name, group = group, subject = subject, deadline = deadline))
                }
            }

            TaskQueue(
                newHomeworkCount = newHw,
                pendingReviewsCount = countReviews,
                oldestHwWaitDays = actualHwDays,
                oldestReviewWaitDays = reviewDays,
                oldestHwWaitHours = actualHwHours,
                reviewStudents = studentsList
            )
        } catch (_: Exception) {
            TaskQueue()
        }
    }

    fun parseAttendanceStatus(rawJsonStr: String): Boolean? {
        return try {
            val root = JSONObject(rawJsonStr)

            val studentsArr = root.optJSONArray("students")
            val scheduleArr = root.optJSONArray("schedule")
            val groupsObj = root.optJSONObject("groups")
            val vizitInfo = root.optJSONObject("vizit_info")
                ?: root.optJSONObject("data")?.optJSONObject("vizit_info")
                ?: studentsArr?.optJSONObject(0)

            // If empty response (e.g. schedule: [], no students, no groups, no vizit_info), return null (inconclusive)
            if ((studentsArr == null || studentsArr.length() == 0) &&
                (scheduleArr == null || scheduleArr.length() == 0) &&
                groupsObj == null &&
                vizitInfo == null
            ) {
                return null
            }

            val primaryTeach = vizitInfo?.optString("primary_teach", "")
                ?: root.optString("primary_teach", "")
            val isPrimaryTeacher = primaryTeach == "0" ||
                    (vizitInfo != null && vizitInfo.optInt("primary_teach", -1) == 0) ||
                    root.optInt("primary_teach", -1) == 0

            val theme = (vizitInfo?.optString("theme", "") ?: "")
                .ifBlank { vizitInfo?.optString("setting_theme", "") ?: "" }
                .ifBlank { root.optString("theme", "") }
                .ifBlank { root.optString("setting_theme", "") }
                .trim()

            val hasVisitId = (vizitInfo != null && vizitInfo.optInt("id_vizit", 0) > 0) ||
                    (studentsArr != null && studentsArr.length() > 0 && studentsArr.optJSONObject(0)?.optInt("id_vizit", 0) ?: 0 > 0)

            if (isPrimaryTeacher && theme.isNotBlank()) {
                true
            } else if (hasVisitId && theme.isNotBlank()) {
                true
            } else {
                false
            }
        } catch (_: Exception) {
            null
        }
    }

    fun isPresentsMarked(rawJsonStr: String): Boolean {
        return parseAttendanceStatus(rawJsonStr) ?: false
    }

    /**
     * Best-effort extraction of whether homework was issued for the lesson from `/presents/get-presents`.
     * Returns `true` if explicitly issued, `false` if explicitly not issued, or `null` if the
     * payload does not expose a homework status field (to avoid false-positive reminders).
     */
    fun parseHomeworkIssuedStatus(rawJsonStr: String): Boolean? {
        return try {
            val root = JSONObject(rawJsonStr)
            val studentsArr = root.optJSONArray("students")
            var lastVizitStudent: JSONObject? = null
            if (studentsArr != null) {
                for (i in 0 until studentsArr.length()) {
                    val s = studentsArr.optJSONObject(i) ?: continue
                    if (s.optLong("id_vizit", 0L) > 0L) {
                        lastVizitStudent = s
                    }
                }
            }
            val vizitInfo = root.optJSONObject("vizit_info")
                ?: root.optJSONObject("data")?.optJSONObject("vizit_info")
                ?: lastVizitStudent
                ?: studentsArr?.optJSONObject(0)
            val recoverable = root.optJSONObject("recoverable_theme")
            val curSpec = root.optJSONObject("cur_spec")

            val containers = listOfNotNull(vizitInfo, lastVizitStudent, studentsArr?.optJSONObject(0), recoverable, curSpec, root).distinct()
            val booleanKeys = listOf(
                "issue_homework",
                "homework_issued",
                "has_homework",
                "is_homework",
                "dz_issued",
                "has_dz"
            )
            val idOrObjectKeys = listOf(
                "id_homework",
                "homework_id",
                "id_dz",
                "homework"
            )

            for (obj in containers) {
                for (key in booleanKeys) {
                    if (obj.has(key) && !obj.isNull(key)) {
                        when (val v = obj.opt(key)) {
                            is Boolean -> return v
                            is Number -> return v.toInt() != 0
                            is String -> when (v.trim().lowercase()) {
                                "true", "1" -> return true
                                "false", "0" -> return false
                            }
                        }
                    }
                }
                for (key in idOrObjectKeys) {
                    if (obj.has(key) && !obj.isNull(key)) {
                        when (val v = obj.opt(key)) {
                            is org.json.JSONObject -> return v.length() > 0
                            is org.json.JSONArray -> return v.length() > 0
                            is Boolean -> return v
                            is Number -> return v.toLong() > 0L
                            is String -> {
                                val s = v.trim().lowercase()
                                if (s.isNotEmpty() && s != "null" && s != "0" && s != "false") {
                                    return true
                                }
                                if (s == "0" || s == "false") {
                                    return false
                                }
                            }
                        }
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun parseLessonJournal(rawJsonStr: String): LessonJournal? {
        return try {
            val root = JSONObject(rawJsonStr)
            val studentsArr = root.optJSONArray("students") ?: return null

            val curSpec = root.optJSONObject("cur_spec")
            val recoverable = root.optJSONObject("recoverable_theme")

            val groupsList = mutableListOf<JournalGroup>()
            val groupsObj = root.optJSONObject("groups")
            if (groupsObj != null) {
                val keys = groupsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val gObj = groupsObj.optJSONObject(key)
                    val gId = gObj?.let { cleanJsonString(it, "id_tgroups") }?.ifEmpty { key } ?: key
                    val gName = gObj?.let { cleanJsonString(it, "name_tgroups") }?.ifEmpty { gId } ?: gId
                    groupsList.add(JournalGroup(id = gId, name = gName))
                }
            }

            val students = mutableListOf<StudentJournalEntry>()
            var lastVizitStudent: JSONObject? = null

            for (i in 0 until studentsArr.length()) {
                val s = studentsArr.optJSONObject(i) ?: continue
                val idVizit = s.optLong("id_vizit", 0L)
                if (idVizit > 0L) {
                    lastVizitStudent = s
                }
                val idStud = cleanJsonString(s, "id_stud")
                if (idStud.isEmpty()) continue
                val fio = cleanJsonString(s, "fio_stud")
                    .ifEmpty { cleanJsonString(s, "fio_student") }
                    .ifEmpty { "Студент" }
                val wasRaw = cleanJsonString(s, "was")
                val was = wasRaw.toIntOrNull()
                val mark2 = cleanJsonString(s, "mark2").let { if (it == "0" || it == "-") "" else it }
                val mark4 = cleanJsonString(s, "mark4").let { if (it == "0" || it == "-") "" else it }

                students.add(
                    StudentJournalEntry(
                        idStud = idStud,
                        idVizit = idVizit,
                        fullName = fio,
                        was = was,
                        mark2 = mark2,
                        mark4 = mark4
                    )
                )
            }

            val refStudent = lastVizitStudent ?: studentsArr.optJSONObject(0)
            val theme = refStudent?.let { cleanJsonString(it, "theme") }.orEmpty()
                .ifBlank { recoverable?.let { cleanJsonString(it, "theme") }.orEmpty() }
            val primaryTeach = refStudent?.let { cleanJsonString(it, "primary_teach") }.orEmpty()
                .ifBlank { recoverable?.let { cleanJsonString(it, "primary_teach") }.orEmpty() }
                .ifBlank { "0" }
            val publicWeekId = refStudent?.let { cleanJsonString(it, "public_week_id") }.orEmpty()
                .ifBlank { recoverable?.let { cleanJsonString(it, "public_week_id") }.orEmpty() }

            LessonJournal(
                curLenta = cleanJsonString(root, "cur_lenta"),
                curGroup = cleanJsonString(root, "cur_group"),
                curDate = cleanJsonString(root, "cur_date"),
                curSchedule = cleanJsonString(root, "cur_schedule"),
                specId = curSpec?.let { cleanJsonString(it, "id_spec") }.orEmpty(),
                specSource = curSpec?.let { cleanJsonString(it, "source") }.orEmpty(),
                idBaseSpec = curSpec?.let { cleanJsonString(it, "id_base_spec") }.orEmpty(),
                publicWeekId = publicWeekId,
                scheduleType = cleanJsonString(root, "scheduleType").ifEmpty { "planned" },
                primaryTeach = primaryTeach,
                theme = theme,
                canSetTheme = root.optBoolean("can_set_theme", true),
                hasPrevLesson = root.optInt("prev_lenta", 0) == 1 || root.optBoolean("prev_lenta", false),
                groups = groupsList,
                students = students
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun cleanJsonString(obj: org.json.JSONObject, key: String): String {
        if (obj.isNull(key)) return ""
        val v = obj.optString(key, "").trim()
        return if (v.equals("null", ignoreCase = true)) "" else v
    }
}
