package ru.topacademy.omni.domain.util

import ru.topacademy.omni.domain.model.Lesson
import java.time.Duration
import java.time.Instant

object LessonBoundaryCalculator {

    /**
     * Returns the earliest instant strictly after [nowInstant] when any lesson in [lessons]
     * transitions state (either starts or ends).
     *
     * Adds 1 second to start/end instants so that [LessonStateCalculator.determineStatus]
     * evaluates strictly past the boundary (since determineStatus treats now == end as LIVE_ACTIVE).
     */
    fun nextTransitionInstant(
        lessons: List<Lesson>,
        nowInstant: Instant = Instant.now()
    ): Instant? {
        var earliest: Instant? = null
        for (lesson in lessons) {
            val startTarget = BranchTimeZoneResolver.lessonStartInstant(lesson)?.plusSeconds(1)
            if (startTarget != null && startTarget.isAfter(nowInstant)) {
                if (earliest == null || startTarget.isBefore(earliest)) {
                    earliest = startTarget
                }
            }
            val endTarget = BranchTimeZoneResolver.lessonEndInstant(lesson)?.plusSeconds(1)
            if (endTarget != null && endTarget.isAfter(nowInstant)) {
                if (earliest == null || endTarget.isBefore(earliest)) {
                    earliest = endTarget
                }
            }
        }
        return earliest
    }

    /**
     * Returns the earliest instant strictly after [nowInstant] when any lesson in [lessons] ends
     * (+1 second so it is strictly past endInstant).
     */
    fun nextLessonEndInstant(
        lessons: List<Lesson>,
        nowInstant: Instant = Instant.now()
    ): Instant? {
        var earliest: Instant? = null
        for (lesson in lessons) {
            val endTarget = BranchTimeZoneResolver.lessonEndInstant(lesson)?.plusSeconds(1) ?: continue
            if (endTarget.isAfter(nowInstant) && (earliest == null || endTarget.isBefore(earliest))) {
                earliest = endTarget
            }
        }
        return earliest
    }

    /**
     * Returns the earliest instant strictly after [nowInstant] that is [delayMinutes] after
     * a lesson's end time.
     */
    fun nextReminderInstant(
        lessons: List<Lesson>,
        nowInstant: Instant = Instant.now(),
        delayMinutes: Long = 30L
    ): Instant? {
        val delay = Duration.ofMinutes(delayMinutes)
        var earliest: Instant? = null
        for (lesson in lessons) {
            val end = BranchTimeZoneResolver.lessonEndInstant(lesson) ?: continue
            val reminderAt = end.plus(delay)
            if (reminderAt.isAfter(nowInstant) && (earliest == null || reminderAt.isBefore(earliest))) {
                earliest = reminderAt
            }
        }
        return earliest
    }

    /**
     * Returns true if at least one lesson in [lessons] crossed its end boundary (`endInstant + 1s`)
     * between [beforeInstant] (exclusive of having already passed it) and [afterInstant] (inclusive).
     */
    fun hasLessonEndedBetween(
        lessons: List<Lesson>,
        beforeInstant: Instant,
        afterInstant: Instant
    ): Boolean {
        if (afterInstant.isBefore(beforeInstant)) return false
        return lessons.any { lesson ->
            val endTarget = BranchTimeZoneResolver.lessonEndInstant(lesson)?.plusSeconds(1) ?: return@any false
            beforeInstant.isBefore(endTarget) && !afterInstant.isBefore(endTarget)
        }
    }

    /**
     * Returns lessons that ended at least [delayMinutes] ago and at most [maxAgeHours] ago
     * relative to [nowInstant].
     */
    fun findLessonsDueForReminder(
        lessons: List<Lesson>,
        nowInstant: Instant = Instant.now(),
        delayMinutes: Long = 30L,
        maxAgeHours: Long = 6L
    ): List<Lesson> {
        val delay = Duration.ofMinutes(delayMinutes)
        val maxAge = Duration.ofHours(maxAgeHours)
        return lessons.filter { lesson ->
            val end = BranchTimeZoneResolver.lessonEndInstant(lesson) ?: return@filter false
            val reminderAt = end.plus(delay)
            val expiryAt = end.plus(maxAge)
            !nowInstant.isBefore(reminderAt) && !nowInstant.isAfter(expiryAt)
        }
    }
}
