package ru.topacademy.omni.domain.model

data class Branch(
    val cityId: String,
    val cityName: String,
    val category: String, // "COLLEGE", "ACADEMY", "SCHOOL", "ONLINE"
    val colorHex: String
)

data class Lesson(
    val id: String,
    val date: String, // "YYYY-MM-DD"
    val dayOfWeek: Int, // 1..7 (1 = Mon)
    val lentaNum: Int,
    val startTime: String, // "09:40"
    val endTime: String, // "11:10"
    val subject: String,
    val room: String,
    val group: String,
    val branchId: String,
    val branchName: String,
    val branchCategory: String,
    val branchColor: String,
    val isAttendanceMarked: Boolean = false
)

enum class LessonStatus {
    LIVE_ACTIVE,   // Идёт пара (зеленый)
    NEXT_UPCOMING, // Следующая пара (янтарный / синий)
    SCHEDULED,     // Предстоящая пара
    PAST_MARKED,   // Завершена и отмечена (зеленая галочка / приглушенная)
    PAST_UNMARKED  // Завершена, но НЕ отмечена (янтарное предупреждение)
}

data class TeacherProfile(
    val id: String,
    val name: String,
    val email: String,
    val branches: List<Branch> = emptyList()
)

data class ReviewStudent(
    val name: String,
    val group: String,
    val subject: String,
    val deadline: String
)

data class TaskQueue(
    val newHomeworkCount: Int = 0,
    val pendingReviewsCount: Int = 0,
    val oldestHwWaitDays: Int = 0,
    val oldestReviewWaitDays: Int = 0,
    val oldestHwWaitHours: Int = 0,
    val reviewStudents: List<ReviewStudent> = emptyList()
)

data class DaySchedule(
    val date: String,
    val dayOfWeek: Int,
    val lessons: List<Lesson> = emptyList()
)

data class WeekSchedule(
    val weekOffset: Int,
    val weekRangeLabel: String,
    val days: List<DaySchedule> = emptyList()
)

/**
 * Ephemeral in-memory only journal models for the currently opened lesson.
 * Never persisted to Room, SharedPreferences, or logs.
 */
data class StudentJournalEntry(
    val idStud: String,
    val idVizit: Long,
    val fullName: String,
    val was: Int?,       // 1 = present, 2 = late, 0 = absent, null = unmarked
    val mark2: String,   // control work grade ("1".."5" or "")
    val mark4: String    // classwork grade ("1".."5" or "")
)

data class JournalGroup(
    val id: String,
    val name: String
)

data class LessonJournal(
    val curLenta: String,
    val curGroup: String,
    val curDate: String,
    val curSchedule: String,
    val specId: String,
    val specSource: String,
    val idBaseSpec: String,
    val publicWeekId: String,
    val scheduleType: String,
    val primaryTeach: String,
    val theme: String,
    val canSetTheme: Boolean,
    val hasPrevLesson: Boolean = false,
    val groups: List<JournalGroup> = emptyList(),
    val allowedMarks: List<String> = emptyList(),
    val students: List<StudentJournalEntry>
)
