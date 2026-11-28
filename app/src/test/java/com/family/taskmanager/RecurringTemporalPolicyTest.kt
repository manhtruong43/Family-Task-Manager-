package com.family.taskmanager

import com.family.taskmanager.data.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class RecurringTemporalPolicyTest {
    private val schedule = RecurringSchedule("s", "f", "Read", createdByUserId = "mom",
        taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 3, dueMinuteOfDay = 20 * 60)

    @Test fun sundayMidnightHasNoUsableSunday_butEveningDoes() {
        val monday = LocalDate.of(2026, 11, 23)
        val saturday = monday.plusDays(5).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val weekStart = monday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(1, schedule.copy(dueMinuteOfDay = 0).usableWorkDays(saturday, ZoneOffset.UTC))
        assertEquals(2, schedule.usableWorkDays(saturday, ZoneOffset.UTC))
        assertEquals(6, schedule.copy(dueMinuteOfDay = 0).usableWorkDays(weekStart, ZoneOffset.UTC))
        assertEquals(7, schedule.usableWorkDays(weekStart, ZoneOffset.UTC))
        val expired = schedule.copy(dueMinuteOfDay = 0).dueAtMillis(monday, ZoneOffset.UTC)
        assertEquals(0, schedule.copy(dueMinuteOfDay = 0).usableWorkDays(expired, ZoneOffset.UTC))
    }

    @Test fun eveningDeadlinesKeepWallClockTimeAcrossBothDstTransitions() {
        val zone = ZoneId.of("America/New_York")
        val spring = schedule.dueAtMillis(LocalDate.of(2026, 3, 2), zone)
        val fall = schedule.dueAtMillis(LocalDate.of(2026, 10, 26), zone)
        assertEquals(Instant.parse("2026-03-09T00:00:00Z").toEpochMilli(), spring)
        assertEquals(Instant.parse("2026-11-02T01:00:00Z").toEpochMilli(), fall)
        assertEquals(20, Instant.ofEpochMilli(spring).atZone(zone).hour)
        assertEquals(20, Instant.ofEpochMilli(fall).atZone(zone).hour)
        listOf(LocalDate.of(2026, 3, 7), LocalDate.of(2026, 10, 31)).forEach { saturday ->
            val now = saturday.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            assertEquals(2, schedule.usableWorkDays(now, zone))
        }
    }

    @Test fun gapsShiftForward_andOverlapsUseEarlierOffset() {
        val zone = ZoneId.of("America/New_York")
        val gap = schedule.copy(dueMinuteOfDay = 150)
            .dueAtMillis(LocalDate.of(2026, 3, 2), zone)
        val overlap = schedule.copy(dueMinuteOfDay = 90)
            .dueAtMillis(LocalDate.of(2026, 10, 26), zone)
        assertEquals(Instant.parse("2026-03-08T07:30:00Z").toEpochMilli(), gap)
        assertEquals(3, Instant.ofEpochMilli(gap).atZone(zone).hour)
        assertEquals(30, Instant.ofEpochMilli(gap).atZone(zone).minute)
        assertEquals(Instant.parse("2026-11-01T05:30:00Z").toEpochMilli(), overlap)
        assertEquals(ZoneOffset.ofHours(-4), Instant.ofEpochMilli(overlap).atZone(zone).offset)
    }

    @Test fun generatedTasksUseTheSameResolvedDeadline() {
        val zone = ZoneId.of("America/New_York")
        val monday = LocalDate.of(2026, 3, 2)
        val mom = User("mom", "Mom", "mom@test", familyId = "f", role = UserRole.ADMIN)
        val na = User("na", "Na", "na@test", familyId = "f")
        val dedicated = schedule.copy(assignedToUserId = na.id, assignedToUserName = na.name)
        val task = dedicated.tasksForOccurrence(monday, listOf(mom, na), 1L, zone).single()
        assertEquals(dedicated.dueAtMillis(monday, zone), task.deadlineTimestamp)
        assertEquals(20, Instant.ofEpochMilli(task.deadlineTimestamp).atZone(zone).hour)
    }
}
