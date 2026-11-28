package com.family.taskmanager

import android.app.Application
import androidx.room.Room
import com.family.taskmanager.data.local.AppDatabase
import com.family.taskmanager.data.model.*
import com.family.taskmanager.data.repository.*
import com.family.taskmanager.data.service.NotificationPreferences
import com.family.taskmanager.data.service.PushNotificationService
import com.family.taskmanager.ui.calendar.projectedRecurringTasks
import com.family.taskmanager.ui.task.UnifiedRecurringDraft
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WeeklyFlexibleScheduleTest {
    private lateinit var db: AppDatabase
    private lateinit var schedules: RecurringScheduleRepository
    private lateinit var tasks: TaskRepository
    private lateinit var families: FamilyRepository
    private val monday = LocalDate.of(2099, 6, 1) // Monday; independent of the device's real clock
        .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
    private val mom = User("mom", "Mom", "m@test", role = UserRole.ADMIN, familyId = "f")
    private val dad = User("dad", "Dad", "d@test", role = UserRole.ADMIN, familyId = "f")
    private val na = User("na", "Na", "n@test", familyId = "f")
    private val bin = User("bin", "Bin", "b@test", familyId = "f")
    private val other = User("other", "Other", "o@test", familyId = "f")
    private val members get() = listOf(mom, dad, na, bin, other)
    private val input = RecurringScheduleInput(
        title = "Read", description = "", assigneeId = "", priority = TaskPriority.MEDIUM,
        points = 10, repeatType = RepeatType.WEEKLY, daysOfWeekMask = 0,
        dueMinuteOfDay = 1200, assignmentMode = RecurringAssignmentMode.EACH_MEMBER,
        taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 3,
        selectedAssigneeIds = listOf(na.id, bin.id)
    )

    private fun day(date: LocalDate) {
        val clock = Clock.fixed(date.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        schedules.clock = clock
        tasks.clock = clock
    }
    private suspend fun allTasks() = db.taskDao().getTasksByFamily("f").first()
    private suspend fun schedule() = db.recurringScheduleDao().getByFamilyOnce("f").single()

    @Before fun setup() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        db.familyDao().insertFamily(FamilyGroup("f", "Family", "123456", mom.id))
        members.forEach { db.userDao().insertUser(it) }
        val push = PushNotificationService(context, NotificationPreferences(context).also { it.setEnabled(false) })
        val notifications = NotificationRepository(db.notificationDao(), push)
        schedules = RecurringScheduleRepository(context, db, notifications)
        families = FamilyRepository(db, db.familyDao(), db.userDao(), RewardRepository(context, db, db.rewardDao(), notifications))
        tasks = TaskRepository(context, db, db.taskDao(), db.userDao(), db.notificationDao(), db.taskReactionDao(), push)
        day(monday)
    }
    @After fun cleanup() { db.close() }

    @Test fun weeklyGoalsAreIndependentAndNextWeekDoesNotResetPreviousProgress() = runBlocking<Unit> {
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(mom, null, input, "create"))
        val first = allTasks()
        assertEquals(setOf(na.id, bin.id), first.map { it.assignedToUserId }.toSet())
        assertTrue(first.all { it.isFlexibleWeekly && it.targetCount == 3 && it.completedCount == 0 && !it.openToAll })
        val naTask = first.single { it.assignedToUserId == na.id }
        assertEquals(monday.plusDays(6).atTime(20, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), naTask.deadlineTimestamp)
        assertEquals(TaskActionResult.SUCCESS, tasks.submitTaskProof(naTask.id, "proof.jpg", "", na))
        assertEquals(TaskActionResult.SUCCESS, tasks.approveTask(db.taskDao().getTaskById(naTask.id)!!, mom))
        assertEquals(TaskActionResult.DAILY_LIMIT_REACHED, tasks.submitTaskProof(naTask.id, "again.jpg", "", na))
        val retained = db.taskDao().getTaskById(naTask.id)!!
        val inbox = db.notificationDao().getNotificationsByUser(na.id).first().size
        day(monday.plusDays(1))
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(RecurringResult.ALREADY_CREATED, schedules.saveSchedule(mom, null, input, "create"))
        assertEquals(2, allTasks().size)
        assertEquals(inbox, db.notificationDao().getNotificationsByUser(na.id).first().size)
        day(monday.plusWeeks(1).plusDays(2)) // no app launch on Monday: generate this week's goals on Wednesday
        assertEquals(2, schedules.generateDueTasks())
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(retained, db.taskDao().getTaskById(naTask.id))
        val next = allTasks().filter { it.id !in first.map { old -> old.id }.toSet() }
        assertEquals(2, next.size)
        assertTrue(next.all { it.completedCount == 0 && it.proofImageUrl.isEmpty() && it.submissionRevision == 0 })
        assertEquals(10, db.userDao().getUserByIdSync(na.id)!!.points)
        assertEquals(1, db.taskApprovalDao().getByFamily("f").size)
    }

    @Test fun tooFewDaysInFirstWeek_defersUntilNextWeek() = runBlocking<Unit> {
        day(monday.plusDays(5)) // Saturday: 3 distinct work days no longer fit
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(mom, null, input, "late"))
        assertTrue(allTasks().isEmpty())
        assertEquals(monday.toEpochDay(), schedule().lastGeneratedEpochDay)
        day(monday.plusWeeks(1))
        assertEquals(2, schedules.generateDueTasks())
        assertEquals(0, schedules.generateDueTasks())
    }

    @Test fun selectedRecipientsAndManagementPolicyAreValidatedTransactionally() = runBlocking<Unit> {
        schedules.saveSchedule(mom, null, input.copy(selectedAssigneeIds = listOf(dad.id, na.id)), "create")
        val original = schedule()
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.saveSchedule(dad, original.id,
            input.copy(title = "More points", points = 99), "edit"))
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.setActive(dad, original.id, false))
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.deleteSchedule(dad, original.id))
        assertEquals(original, schedule())
        db.userDao().insertUser(bin.copy(familyId = "other-family"))
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.saveSchedule(mom, original.id, input, "edit2"))
        assertEquals(original, schedule())
    }

    @Test fun pauseAndEditAffectFutureWeeksOnly_andDedicatedDepartureNeverCreatesSharedFlexibleWork() = runBlocking<Unit> {
        schedules.saveSchedule(mom, null, input.copy(assigneeId = na.id, selectedAssigneeIds = emptyList()), "single")
        val originalTasks = allTasks()
        val id = schedule().id
        assertEquals(RecurringResult.PAUSED, schedules.setActive(mom, id, false))
        day(monday.plusWeeks(1))
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(mom, id,
            input.copy(assigneeId = na.id, selectedAssigneeIds = emptyList(), targetCount = 4, title = "New goal")))
        assertFalse(schedule().isActive)
        assertEquals(originalTasks, allTasks())
        assertEquals(RecurringResult.RESUMED, schedules.setActive(mom, id, true))
        assertEquals(2, allTasks().size)
        assertEquals(4, allTasks().single { it.id != originalTasks.single().id }.targetCount)
        db.familyDao().releaseSchedules("f", na.id)
        assertFalse(schedule().isActive)
        day(monday.plusWeeks(2))
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(2, allTasks().size)
    }

    @Test fun projectionsCountActualWeeklyRecipientsAndUseSundayDeadline() = runBlocking<Unit> {
        schedules.saveSchedule(mom, null, input, "create")
        val stored = schedule()
        val future = monday.plusWeeks(1)
        val projected = projectedRecurringTasks(future, listOf(stored), members, na, false, ZoneOffset.UTC)
        assertEquals(2, projected.size)
        assertTrue(projected.all { it.isFlexibleWeekly && it.targetCount == 3 })
        assertEquals(1, projectedRecurringTasks(future, listOf(stored), members, na, true, ZoneOffset.UTC).size)
        assertTrue(projectedRecurringTasks(future.plusDays(1), listOf(stored), members, na, false, ZoneOffset.UTC).isEmpty())
        assertTrue(projectedRecurringTasks(monday, listOf(stored), members, na, false, ZoneOffset.UTC).isEmpty())
    }

    @Test fun invalidFlexibleSharedModeAndTargetAreRejected() = runBlocking<Unit> {
        assertEquals(RecurringResult.INVALID_CONFIGURATION, schedules.saveSchedule(mom, null,
            input.copy(assignmentMode = RecurringAssignmentMode.SHARED), "shared"))
        assertEquals(RecurringResult.INVALID_CONFIGURATION, schedules.saveSchedule(mom, null,
            input.copy(targetCount = 8), "count"))
        assertTrue(db.recurringScheduleDao().getByFamilyOnce("f").isEmpty())
        assertTrue(allTasks().isEmpty())
    }

    private suspend fun inboxCounts(vararg extra: User): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        (members + extra).distinctBy { it.id }.forEach {
            counts[it.id] = db.notificationDao().getNotificationsByUser(it.id).first().size
        }
        return counts
    }

    @Test fun departedDedicatedRecipientCannotBeResumedWithoutExplicitReassignment() = runBlocking<Unit> {
        schedules.saveSchedule(mom, null, input.copy(assigneeId = na.id, selectedAssigneeIds = emptyList()), "single")
        val id = schedule().id
        assertTrue(families.leaveFamily(na.id) is FamilyResult.Success)
        val paused = schedule()
        assertFalse(paused.isActive)
        assertEquals(na.id, paused.assignedToUserId)
        assertEquals("Na", paused.assignedToUserName)
        val retainedTasks = allTasks()
        val inbox = inboxCounts()
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.setActive(mom, id, true))
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(paused, schedule())
        assertEquals(retainedTasks, allTasks())
        assertEquals(inbox, inboxCounts())
        day(monday.plusWeeks(1))
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(mom, id,
            input.copy(assigneeId = bin.id, selectedAssigneeIds = emptyList())))
        assertFalse(schedule().isActive)
        assertEquals(RecurringResult.RESUMED, schedules.setActive(mom, id, true))
        val newTasks = allTasks().filter { row -> retainedTasks.none { it.id == row.id } }
        assertEquals(listOf(bin.id), newTasks.map { it.assignedToUserId })
        assertEquals(inbox.getValue(other.id), inboxCounts().getValue(other.id))
        assertEquals(inbox.getValue(dad.id), inboxCounts().getValue(dad.id))
    }

    @Test fun managerDeparturePrefersAnUnselectedParent_soSelectedParentKeepsTheirGoal() = runBlocking<Unit> {
        val manager = dad.copy(id = "zz-manager", name = "Other parent", email = "z@test")
        db.userDao().insertUser(manager)
        schedules.saveSchedule(mom, null, input.copy(selectedAssigneeIds = listOf(dad.id, na.id)), "parents")
        val originalIds = allTasks().map { it.id }.toSet()
        assertTrue(families.leaveFamily(mom.id) is FamilyResult.Success)
        val transferred = schedule()
        assertEquals(manager.id, transferred.createdByUserId)
        assertEquals(setOf(dad.id, na.id), transferred.selectedAssigneeIds.toSet())
        assertTrue(transferred.isActive)
        day(monday.plusWeeks(1))
        assertEquals(2, schedules.generateDueTasks())
        val next = allTasks().filter { it.id !in originalIds }
        assertEquals(setOf(dad.id, na.id), next.map { it.assignedToUserId }.toSet())
        assertTrue(next.all { it.createdByUserId == manager.id })
    }

    @Test fun noEligibleManagerPausesWithoutDroppingRecipients_andRequiresAnExplicitRecoveryEdit() = runBlocking<Unit> {
        val otherParent = dad.copy(id = "zz-parent", name = "Other parent", email = "z@test")
        db.userDao().insertUser(otherParent)
        val selected = input.copy(selectedAssigneeIds = listOf(dad.id, otherParent.id))
        schedules.saveSchedule(mom, null, selected, "no-manager")
        val originalTasks = allTasks()
        assertTrue(families.leaveFamily(mom.id) is FamilyResult.Success)
        val paused = schedule()
        assertFalse(paused.isActive)
        assertEquals(selected.selectedAssigneeIds.toSet(), paused.selectedAssigneeIds.toSet())
        assertTrue(paused.canEditBy(dad, members.filter { it.id != mom.id } + otherParent))
        assertFalse(paused.canBeManagedBy(dad, members.filter { it.id != mom.id } + otherParent))
        val inbox = inboxCounts(otherParent)
        day(monday.plusWeeks(1))
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.setActive(dad, paused.id, true))
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.saveSchedule(dad, paused.id, selected.copy(points = 99)))
        assertEquals(originalTasks, allTasks())
        assertEquals(inbox, inboxCounts(otherParent))
        // Dad explicitly removes himself from future recipients before taking management.
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(dad, paused.id,
            selected.copy(selectedAssigneeIds = listOf(otherParent.id))))
        assertEquals(dad.id, schedule().createdByUserId)
        assertFalse(schedule().isActive)
        assertEquals(RecurringResult.RESUMED, schedules.setActive(dad, paused.id, true))
        val newTasks = allTasks().filter { row -> originalTasks.none { it.id == row.id } }
        assertEquals(listOf(otherParent.id), newTasks.map { it.assignedToUserId })
    }

    @Test fun subsetEditRemovesOnlyDepartedMember_andKeepsOtherRecipients() = runBlocking<Unit> {
        val selected = input.copy(selectedAssigneeIds = listOf(na.id, bin.id, other.id))
        schedules.saveSchedule(mom, null, selected, "subset")
        assertTrue(families.leaveFamily(other.id) is FamilyResult.Success)
        val id = schedule().id
        val before = allTasks()
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.saveSchedule(mom, id, selected.copy(title = "Rename")))
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(mom, id,
            selected.copy(title = "Rename", selectedAssigneeIds = listOf(na.id, bin.id))))
        assertEquals(listOf(bin.id, na.id), schedule().selectedAssigneeIds)
        assertEquals(before, allTasks())
        day(monday.plusWeeks(1))
        assertEquals(2, schedules.generateDueTasks())
        val next = allTasks().filter { row -> before.none { it.id == row.id } }
        assertEquals(setOf(na.id, bin.id), next.map { it.assignedToUserId }.toSet())
    }

    @Test fun saturdayToSundayMidnightDefersCreationResumeAndRawGeneration() = runBlocking<Unit> {
        day(monday.plusDays(5))
        val midnight = input.copy(dueMinuteOfDay = 0, targetCount = 2)
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(mom, null, midnight, "midnight"))
        val first = schedule()
        assertTrue(allTasks().isEmpty())
        assertEquals(monday.toEpochDay(), first.lastGeneratedEpochDay)
        val raw = first.copy(id = "raw-midnight", lastGeneratedEpochDay = -1L)
        db.recurringScheduleDao().upsert(raw)
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(RecurringResult.PAUSED, schedules.setActive(mom, raw.id, false))
        assertEquals(RecurringResult.RESUMED, schedules.setActive(mom, raw.id, true))
        assertTrue(allTasks().isEmpty())
        assertTrue(inboxCounts().values.all { it == 0 })
        day(monday.plusWeeks(1))
        assertEquals(4, schedules.generateDueTasks())
        assertEquals(0, schedules.generateDueTasks())
        assertTrue(allTasks().all { it.targetCount == 2 })
    }

    @Test fun sevenRoundsCannotFitBeforeSundayMidnight_butFitBeforeSundayEvening() = runBlocking<Unit> {
        assertEquals(RecurringResult.INVALID_CONFIGURATION,
            schedules.saveSchedule(mom, null, input.copy(dueMinuteOfDay = 0, targetCount = 7), "invalid"))
        val legacy = RecurringSchedule("old-midnight", "f", "Read", createdByUserId = mom.id,
            taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 7, dueMinuteOfDay = 0,
            assignmentMode = RecurringAssignmentMode.EACH_MEMBER, selectedAssigneeIds = listOf(na.id, bin.id),
            isActive = false)
        db.recurringScheduleDao().upsert(legacy)
        assertEquals(RecurringResult.INVALID_CONFIGURATION, schedules.setActive(mom, legacy.id, true))
        db.recurringScheduleDao().upsert(legacy.copy(isActive = true))
        assertEquals(0, schedules.generateDueTasks())
        assertFalse(db.recurringScheduleDao().getById(legacy.id)!!.isActive)
        assertTrue(allTasks().isEmpty())
        assertTrue(inboxCounts().values.all { it == 0 })
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(mom, null, input.copy(targetCount = 7), "evening"))
        assertEquals(2, allTasks().size)
        assertTrue(allTasks().all { it.targetCount == 7 })
    }

    @Test fun flexibleDraftAndRecipientIdsRoundTripWithoutChangingScope() {
        val converter = RecurringRecipientIdsConverter()
        val ids = listOf("a&b", "c+d", "name space", "na")
        assertEquals(ids, converter.decode(converter.encode(ids)))
        val draft = UnifiedRecurringDraft("request", null, "Read", "", "10", TaskPriority.MEDIUM,
            ids, RecurringAssignmentMode.EACH_MEMBER, RepeatType.WEEKLY, 1, 1200,
            TaskMode.FLEXIBLE_WEEKLY, 4)
        assertEquals(draft, UnifiedRecurringDraft.fromBundle(draft.toBundle()))
    }
}
