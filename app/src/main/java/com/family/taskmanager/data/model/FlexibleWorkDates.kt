package com.family.taskmanager.data.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Cùng cách đếm ngày thực sự có thời gian để làm, dùng cho nhập mục tiêu và nhắc tiến độ. */
object FlexibleWorkDates {
    fun countAvailable(
        nowMillis: Long,
        deadlineMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        excludedEpochDays: Set<Long> = emptySet(),
        limit: Int = Task.MAX_FLEXIBLE_TARGET_COUNT
    ): Int {
        if (deadlineMillis <= nowMillis || limit <= 0) return 0
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val last = Instant.ofEpochMilli(deadlineMillis).atZone(zone).toLocalDate()
        var date = today
        var count = 0
        while (!date.isAfter(last) && count < limit) {
            val start = maxOf(nowMillis, date.atStartOfDay(zone).toInstant().toEpochMilli())
            val end = minOf(deadlineMillis, date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            if (start < end && date.toEpochDay() !in excludedEpochDays) count++
            date = date.plusDays(1)
        }
        return count
    }

    fun latestStartDate(deadlineMillis: Long, rounds: Int, zone: ZoneId): LocalDate? {
        if (deadlineMillis <= 0 || rounds !in 1..Task.MAX_FLEXIBLE_TARGET_COUNT) return null
        var date = Instant.ofEpochMilli(deadlineMillis - 1).atZone(zone).toLocalDate()
        var left = rounds
        while (true) {
            val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = minOf(deadlineMillis, date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            if (start < end && --left == 0) return date
            date = date.minusDays(1)
        }
    }
}
