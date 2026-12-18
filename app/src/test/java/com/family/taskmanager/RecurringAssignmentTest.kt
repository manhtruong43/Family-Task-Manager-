package com.family.taskmanager

import com.family.taskmanager.data.model.RecurringAssignmentMode
import com.family.taskmanager.data.model.RecurringSchedule
import com.family.taskmanager.data.model.TaskStatus
import com.family.taskmanager.data.model.User
import com.family.taskmanager.data.model.UserRole
import com.family.taskmanager.data.repository.TaskPermissions
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Quy tắc sinh nhiệm vụ mỗi kỳ; chạy JVM, không cần thiết bị. */
class RecurringAssignmentTest {
    private val day = LocalDate.of(2026, 11, 12)
    private val mom = User("mom", "Mẹ", "mom@example.test", role = UserRole.ADMIN, familyId = "home")
    private val dad = User("dad", "Bố", "dad@example.test", role = UserRole.ADMIN, familyId = "home")
    private val na = User("na", "Na", "na@example.test", familyId = "home")
    private val bin = User("bin", "Bin", "bin@example.test", familyId = "home")
    private val members = listOf(mom, dad, na, bin)
    private val schedule = RecurringSchedule(
        id = "routine", familyId = "home", title = "Dọn phòng", createdByUserId = mom.id,
        points = 15, dueMinuteOfDay = 20 * 60
    )

    @Test
    fun legacyEveryone_createsOneUnclaimedSharedTask() {
        val task = schedule.tasksForOccurrence(day, members, 123L).single()
        assertEquals(RecurringAssignmentMode.SHARED, schedule.assignmentMode)
        assertEquals(schedule.taskIdFor(day), task.id)
        assertEquals("", task.assignedToUserId)
        assertTrue(task.openToAll)
        assertEquals(TaskStatus.TODO, task.status)
    }

    @Test
    fun eachMember_createsIndependentWorkAndPoints_excludingCreatorAndOtherFamilies() {
        val outsider = bin.copy(id = "outsider", familyId = "elsewhere")
        val tasks = schedule.copy(assignmentMode = RecurringAssignmentMode.EACH_MEMBER)
            .tasksForOccurrence(day, members + outsider + na, 123L)
        assertEquals(setOf(dad.id, na.id, bin.id), tasks.map { it.assignedToUserId }.toSet())
        assertEquals(3, tasks.size)
        assertEquals(3, tasks.map { it.id }.toSet().size)
        assertTrue(tasks.all { !it.openToAll && it.points == 15 && it.status == TaskStatus.TODO })
        val naTask = tasks.single { it.assignedToUserId == na.id }
        val binTask = tasks.single { it.assignedToUserId == bin.id }
        assertTrue(TaskPermissions.canWork(na, naTask))
        assertFalse(TaskPermissions.canWork(bin, naTask))
        assertTrue(TaskPermissions.canWork(bin, binTask))
    }

    @Test
    fun eachOccurrence_usesCurrentMembershipAndNames() {
        val each = schedule.copy(assignmentMode = RecurringAssignmentMode.EACH_MEMBER)
        val oldTasks = each.tasksForOccurrence(day, members, 123L)
        val newMember = bin.copy(id = "new", name = "An")
        val nextMembers = listOf(mom, na.copy(name = "Na mới"), newMember)
        val next = each.tasksForOccurrence(day.plusDays(1), nextMembers, 456L)
        assertEquals(setOf(na.id, newMember.id), next.map { it.assignedToUserId }.toSet())
        assertEquals("Na mới", next.single { it.assignedToUserId == na.id }.assignedToUserName)
        assertEquals("Na", oldTasks.single { it.assignedToUserId == na.id }.assignedToUserName)
        assertTrue(next.all { it.createdAt == 456L })
    }

    @Test
    fun eachMember_excludesSoleParentWhoCannotBeReviewed_butKeepsChildren() {
        val each = schedule.copy(assignmentMode = RecurringAssignmentMode.EACH_MEMBER)
        val remaining = listOf(dad, na, bin) // Người giao đã rời, Bố là phụ huynh duy nhất
        val tasks = each.tasksForOccurrence(day, remaining, 123L)
        assertEquals(setOf(na.id, bin.id), tasks.map { it.assignedToUserId }.toSet())
        assertTrue(tasks.all { TaskPermissions.canReview(dad, it) })
    }

    @Test
    fun dedicatedSchedule_staysOneTask_andUnavailableAssigneeFallsBackToShared() {
        val dedicated = schedule.copy(
            assignedToUserId = dad.id, assignedToUserName = "Tên cũ",
            assignmentMode = RecurringAssignmentMode.EACH_MEMBER
        )
        val task = dedicated.tasksForOccurrence(day, members, 123L).single()
        assertEquals(dad.id, task.assignedToUserId)
        assertEquals(dad.name, task.assignedToUserName)
        assertFalse(task.openToAll)
        assertEquals(schedule.taskIdFor(day), task.id)

        val fallback = dedicated.tasksForOccurrence(day, listOf(dad, na), 123L).single()
        assertTrue(fallback.openToAll)
        assertEquals("", fallback.assignedToUserId)
        assertEquals("", fallback.assignedToUserName)

        // Người nhận đích danh đã rời nhóm: lịch cố định chuẩn hóa về việc chung (kể cả khi selectedAssigneeIds còn chứa admin), lịch linh hoạt trả rỗng.
        val departedFixed = schedule.copy(
            assignedToUserId = "ghost", assignedToUserName = "Người cũ",
            assignmentMode = RecurringAssignmentMode.EACH_MEMBER,
            selectedAssigneeIds = listOf(mom.id, dad.id)
        )
        val normalizedFixed = departedFixed.withCurrentManager(members)
        assertTrue(normalizedFixed.isActive)
        assertEquals(mom.id, normalizedFixed.createdByUserId)
        assertEquals("", normalizedFixed.assignedToUserId)
        assertEquals("", normalizedFixed.assignedToUserName)
        assertEquals(RecurringAssignmentMode.SHARED, normalizedFixed.assignmentMode)
        assertTrue(normalizedFixed.selectedAssigneeIds.isEmpty())
        val sharedTask = departedFixed.tasksForOccurrence(day, members, 123L).single()
        assertTrue(sharedTask.openToAll)
        assertEquals("", sharedTask.assignedToUserId)

        // Lịch giao đích danh còn người nhận: dọn assignmentMode/selectedAssigneeIds thừa để không rò sang editor.
        val liveDedicated = dedicated.copy(selectedAssigneeIds = listOf(mom.id, dad.id))
        val cleanedLive = liveDedicated.withCurrentManager(members)
        assertEquals(dad.id, cleanedLive.assignedToUserId)
        assertEquals(RecurringAssignmentMode.SHARED, cleanedLive.assignmentMode)
        assertTrue(cleanedLive.selectedAssigneeIds.isEmpty())

        val departedFlexible = departedFixed.copy(
            taskMode = com.family.taskmanager.data.model.TaskMode.FLEXIBLE_WEEKLY,
            targetCount = 3
        )
        val cleanedFlex = departedFlexible.withCurrentManager(members)
        assertFalse(cleanedFlex.isActive)
        assertEquals("ghost", cleanedFlex.assignedToUserId)
        assertEquals(RecurringAssignmentMode.SHARED, cleanedFlex.assignmentMode)
        assertTrue(cleanedFlex.selectedAssigneeIds.isEmpty())
        assertTrue(departedFlexible.tasksForOccurrence(day, members, 123L).isEmpty())

        // Lịch linh hoạt không hợp lệ (7 lượt lúc 00:00 Chủ nhật) cũng tự tạm dừng và không dựng task ảo.
        val invalidFlex = schedule.copy(
            taskMode = com.family.taskmanager.data.model.TaskMode.FLEXIBLE_WEEKLY,
            targetCount = 7,
            dueMinuteOfDay = 0,
            assignedToUserId = na.id,
            assignedToUserName = na.name,
            isActive = true
        )
        assertFalse(invalidFlex.withCurrentManager(members).isActive)
        assertTrue(invalidFlex.tasksForOccurrence(day, members, 123L).isEmpty())

        // Nhánh managerId == null (Bố là admin duy nhất và đang nhận lịch linh hoạt đích danh): dọn field nhóm thừa.
        val soleAdminFlex = dedicated.copy(
            taskMode = com.family.taskmanager.data.model.TaskMode.FLEXIBLE_WEEKLY,
            targetCount = 3,
            selectedAssigneeIds = listOf(dad.id, na.id)
        )
        val orphanFlex = soleAdminFlex.withCurrentManager(listOf(dad, na))
        assertFalse(orphanFlex.isActive)
        assertEquals(dad.id, orphanFlex.assignedToUserId)
        assertEquals(RecurringAssignmentMode.SHARED, orphanFlex.assignmentMode)
        assertTrue(orphanFlex.selectedAssigneeIds.isEmpty())

        // Lịch SHARED có selectedAssigneeIds thừa cũng được dọn sạch; familyId rỗng không khớp user tách nhóm.
        val dirtyShared = schedule.copy(
            assignmentMode = RecurringAssignmentMode.SHARED,
            selectedAssigneeIds = listOf(mom.id, na.id)
        )
        assertTrue(dirtyShared.withCurrentManager(members).selectedAssigneeIds.isEmpty())
        val detachedSchedule = schedule.copy(familyId = "", assignedToUserId = mom.id, isActive = true)
        assertSame(detachedSchedule, detachedSchedule.displayForMembers(listOf(mom.copy(familyId = ""))))
        assertTrue(detachedSchedule.hasMissingDedicatedRecipient(listOf(mom.copy(familyId = ""))))
        assertTrue(
            detachedSchedule.copy(taskMode = com.family.taskmanager.data.model.TaskMode.FLEXIBLE_WEEKLY, targetCount = 3)
                .shouldAutoPauseFlexible(listOf(mom.copy(familyId = "")))
        )
        assertEquals("00:00", RecurringSchedule.formatMinuteOfDay(-1))
        assertEquals("23:59", RecurringSchedule.formatMinuteOfDay(1500))
    }

    @Test
    fun occurrenceIds_areStableAcrossRetriesAndMemberOrdering_butNewDayStartsFresh() {
        val each = schedule.copy(assignmentMode = RecurringAssignmentMode.EACH_MEMBER)
        val first = each.tasksForOccurrence(day, members, 123L)
        val retry = each.tasksForOccurrence(day, members.reversed(), 456L)
        assertEquals(first.map { it.id }.toSet(), retry.map { it.id }.toSet())
        val submitted = first.first().copy(status = TaskStatus.COMPLETED, proofImageUrl = "old.jpg")
        val next = each.tasksForOccurrence(day.plusDays(1), members, 789L)
        assertTrue(next.none { fresh -> first.any { it.id == fresh.id } })
        assertTrue(next.all { it.status == TaskStatus.TODO && it.proofImageUrl.isEmpty() && it.submissionRevision == 0 })
        assertEquals(TaskStatus.COMPLETED, submitted.status)
    }

    @Test
    fun deadline_usesRequestedGenerationZone() {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val task = schedule.tasksForOccurrence(day, members, 123L, zone).single()
        assertEquals(day.atTime(20, 0).atZone(zone).toInstant().toEpochMilli(), task.deadlineTimestamp)
        assertNotEquals(schedule.dueAtMillis(day, ZoneOffset.UTC), task.deadlineTimestamp)
    }

    @Test
    fun eachMember_withNobodyEligible_doesNotCreateAnAccidentalSharedTask() {
        val tasks = schedule.copy(assignmentMode = RecurringAssignmentMode.EACH_MEMBER)
            .tasksForOccurrence(day, listOf(mom), 123L)
        assertTrue(tasks.isEmpty())
    }
}
