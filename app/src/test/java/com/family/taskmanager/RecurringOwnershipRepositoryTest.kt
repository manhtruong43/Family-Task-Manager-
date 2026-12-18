package com.family.taskmanager

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import com.family.taskmanager.data.local.AppDatabase
import com.family.taskmanager.data.model.*
import com.family.taskmanager.data.repository.*
import com.family.taskmanager.data.service.NotificationPreferences
import com.family.taskmanager.data.service.PushNotificationService
import com.family.taskmanager.ui.calendar.prepareRecurringEditor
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
class RecurringOwnershipRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var schedules: RecurringScheduleRepository
    private lateinit var families: FamilyRepository
    private val day = LocalDate.of(2026, 11, 12)
    private val mom = User("mom", "Mẹ", "m@example.test", role = UserRole.ADMIN, familyId = "f")
    private val dad = User("dad", "Bố", "d@example.test", role = UserRole.ADMIN, familyId = "f")
    private val na = User("na", "Na", "n@example.test", familyId = "f")
    private val other = User("other", "Phụ huynh khác", "o@example.test", role = UserRole.ADMIN)
    private val each = RecurringSchedule(
        id = "each", familyId = "f", title = "Đọc sách", createdByUserId = mom.id,
        isActive = false, assignmentMode = RecurringAssignmentMode.EACH_MEMBER
    )

    private fun input(points: Int = 20) = RecurringScheduleInput(
        title = "Đọc sách", description = "", assigneeId = "", priority = TaskPriority.MEDIUM,
        points = points, repeatType = RepeatType.DAILY, daysOfWeekMask = 0, dueMinuteOfDay = 1200,
        assignmentMode = RecurringAssignmentMode.EACH_MEMBER
    )

    @Before fun setup() = runBlocking<Unit> {
        val context: Context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        db.familyDao().insertFamily(FamilyGroup(id = "f", name = "Nhà thử", inviteCode = "123456", adminId = mom.id))
        listOf(mom, dad, na).forEach { db.userDao().insertUser(it) }
        db.recurringScheduleDao().upsert(each)
        val preferences = NotificationPreferences(context).also { it.setEnabled(false) }
        val notifications = NotificationRepository(db.notificationDao(), PushNotificationService(context, preferences))
        schedules = RecurringScheduleRepository(context, db, notifications)
        families = FamilyRepository(db, db.familyDao(), db.userDao(), RewardRepository(context, db, db.rewardDao(), notifications))
        schedules.clock = Clock.fixed(day.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
    }

    @After fun cleanup() { db.close() }

    private suspend fun members() = db.userDao().getUsersByFamilySync("f")
    private suspend fun current() = db.recurringScheduleDao().getById(each.id)!!

    @Test fun departureThenParentJoin_keepsSafeManagerAndExcludesTheirFutureWork() = runBlocking<Unit> {
        assertTrue(families.leaveFamily(mom.id) is FamilyResult.Success)
        assertEquals(dad.id, current().createdByUserId)
        val arriving = other.copy(id = "aaa-new") // ID nhỏ hơn Bố không được giành lại lịch đã chuyển quản lý.
        db.userDao().insertUser(arriving)
        assertTrue(families.joinFamilyByCode("123456", arriving) is FamilyResult.Success)
        val joined = db.userDao().getUserByIdSync(arriving.id)!!
        assertEquals(dad.id, current().createdByUserId)
        assertTrue(current().canBeManagedBy(dad, members()))
        assertFalse(current().canBeManagedBy(joined, members()))
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.saveSchedule(joined, each.id, input(99)))
        assertEquals(RecurringResult.RESUMED, schedules.setActive(dad, each.id, true))
        assertEquals(setOf(na.id, joined.id), db.taskDao().getTasksByFamily("f").first().map { it.assignedToUserId }.toSet())
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(dad, each.id, input(50)))
        schedules.clock = Clock.fixed(day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        assertEquals(2, schedules.generateDueTasks())
        val next = db.taskDao().getTasksByFamily("f").first().filter { it.points == 50 }
        assertEquals(2, next.size)
        assertTrue(next.none { it.assignedToUserId == dad.id })
        assertTrue(next.all { it.createdByUserId == dad.id })

        val departedMom = db.userDao().getUserByIdSync(mom.id)!!
        assertTrue(families.joinFamilyByCode("123456", departedMom) is FamilyResult.Success)
        assertEquals(dad.id, current().createdByUserId)
        assertFalse(current().canBeManagedBy(db.userDao().getUserByIdSync(mom.id)!!, members()))
    }

    @Test fun lastReviewer_cannotLeaveWhileRemainingParentHasPendingWork() = runBlocking<Unit> {
        val pending = Task(
            id = "dad-pending", title = "Đang chờ duyệt", familyId = "f", assignedToUserId = dad.id,
            createdByUserId = mom.id, status = TaskStatus.PENDING_APPROVAL, proofImageUrl = "pending.jpg"
        )
        db.taskDao().insertTask(pending)
        assertEquals(FamilyResult.Failure(FamilyError.ADMIN_MUST_STAY), families.leaveFamily(mom.id))
        assertEquals("f", db.userDao().getUserByIdSync(mom.id)!!.familyId)
        assertEquals(mom.id, current().createdByUserId)
        assertEquals(pending, db.taskDao().getTaskById(pending.id))
    }

    @Test fun departureWithTwoOtherParents_keepsManagerAndExistingSubmissions() = runBlocking<Unit> {
        db.userDao().insertUser(other.copy(familyId = "f"))
        val old = Task(
            id = "existing-dad", title = "Việc đã nộp", familyId = "f", assignedToUserId = dad.id,
            createdByUserId = mom.id, status = TaskStatus.PENDING_APPROVAL,
            points = 30, proofImageUrl = "old.jpg", submissionRevision = 1
        )
        db.taskDao().insertTask(old)
        assertTrue(families.leaveFamily(mom.id) is FamilyResult.Success)
        assertEquals(dad.id, current().createdByUserId)
        assertTrue(current().canBeManagedBy(dad, members()))
        assertFalse(current().canBeManagedBy(other.copy(familyId = "f"), members()))
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(dad, each.id, input(90)))
        assertEquals(old, db.taskDao().getTaskById(old.id))
        assertFalse(TaskPermissions.canReview(dad, old))
        assertTrue(TaskPermissions.canReview(other.copy(familyId = "f"), old))
    }

    @Test fun existingOrphans_recoverForActiveAndPausedSchedules_withoutResettingMarkers() = runBlocking<Unit> {
        db.userDao().updateUser(mom.copy(familyId = ""))
        db.userDao().insertUser(other.copy(familyId = "f"))
        db.recurringScheduleDao().upsert(each.copy(isActive = true, lastGeneratedEpochDay = day.toEpochDay()))
        val paused = each.copy(id = "paused")
        db.recurringScheduleDao().upsert(paused)
        assertTrue(current().canBeManagedBy(dad, members()))
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(dad.id, current().createdByUserId)
        assertEquals(day.toEpochDay(), current().lastGeneratedEpochDay)
        assertEquals(RecurringResult.PAUSED, schedules.setActive(dad, paused.id, false))
        assertEquals(dad.id, db.recurringScheduleDao().getById(paused.id)!!.createdByUserId)
        schedules.clock = Clock.fixed(day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        assertEquals(2, schedules.generateDueTasks())
        assertTrue(db.taskDao().getTasksByFamily("f").first().none { it.assignedToUserId == dad.id })
    }

    @Test fun transferFailure_rollsBackDepartureAndFamilyOwnership() = runBlocking<Unit> {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_owner BEFORE INSERT ON recurring_schedules " +
                "WHEN NEW.createdByUserId != \'mom\' " +
                "BEGIN SELECT RAISE(ABORT, 'transfer failed'); END"
        )
        try {
            families.leaveFamily(mom.id)
            fail("Schedule transfer and departure must be atomic")
        } catch (_: SQLiteException) {
            assertEquals("f", db.userDao().getUserByIdSync(mom.id)!!.familyId)
            assertEquals(mom.id, current().createdByUserId)
            assertEquals(mom.id, db.familyDao().getFamilyByIdOnce("f")!!.adminId)
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_owner")
        }
    }

    @Test fun joiningRepairsLegacyOrphan_beforeAddingNewParent() = runBlocking<Unit> {
        db.userDao().updateUser(mom.copy(familyId = ""))
        val arriving = other.copy(id = "aaa-new")
        db.userDao().insertUser(arriving)
        assertTrue(families.joinFamilyByCode("123456", arriving) is FamilyResult.Success)
        assertEquals(dad.id, current().createdByUserId)
        assertTrue(current().canBeManagedBy(dad, members()))
        assertFalse(current().canBeManagedBy(db.userDao().getUserByIdSync(arriving.id)!!, members()))
    }

    @Test fun titleOnlyEditOfRecoveredPausedSchedule_preservesMarkerAndExistingTasks() = runBlocking<Unit> {
        db.userDao().updateUser(mom.copy(familyId = ""))
        schedules.clock = Clock.fixed(day.atTime(23, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val legacy = each.copy(
            title = "Lịch cũ", description = "Giữ mô tả", assignedToUserId = dad.id,
            assignedToUserName = dad.name, points = 17, createdAt = 1000L,
            lastGeneratedEpochDay = day.minusDays(2).toEpochDay(), assignmentMode = RecurringAssignmentMode.SHARED
        )
        db.recurringScheduleDao().upsert(legacy)
        val oldTask = Task(
            id = "existing-progress", title = "Việc cũ", familyId = "f", assignedToUserId = na.id,
            createdByUserId = mom.id, status = TaskStatus.IN_PROGRESS, proofImageUrl = "keep.jpg", points = 17
        )
        db.taskDao().insertTask(oldTask)
        assertTrue(legacy.canBeManagedBy(dad, members()))
        val editor = prepareRecurringEditor(legacy, members(), dad.id)
        val initial = editor.initial!!
        assertEquals("", initial.assignedToUserId)
        val form = RecurringScheduleInput(
            title = initial.title, description = initial.description, assigneeId = initial.assignedToUserId,
            priority = initial.priority, points = initial.points, repeatType = initial.repeatType,
            daysOfWeekMask = initial.daysOfWeekMask, dueMinuteOfDay = initial.dueMinuteOfDay,
            assignmentMode = initial.assignmentMode
        )

        // Không nới quyền repository: dữ liệu tự giao cũ vẫn phải bị từ chối.
        assertEquals(
            RecurringResult.INVALID_ASSIGNEE,
            schedules.saveSchedule(dad, legacy.id, form.copy(assigneeId = dad.id))
        )
        assertEquals(legacy, current())

        // Dùng đúng dữ liệu khởi tạo của editor và chỉ đổi tiêu đề.
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(dad, legacy.id, form.copy(title = "Chỉ đổi tên")))
        assertEquals(initial.copy(title = "Chỉ đổi tên"), current())
        assertFalse(current().isActive)
        assertEquals(legacy.lastGeneratedEpochDay, current().lastGeneratedEpochDay)
        assertEquals(listOf(oldTask), db.taskDao().getTasksByFamily("f").first())
        assertEquals(0, schedules.generateDueTasks())
        assertEquals(listOf(oldTask), db.taskDao().getTasksByFamily("f").first())
    }

    @Test fun legacyDedicatedToSoleParent_canRecoverSafelyAsShared() = runBlocking<Unit> {
        db.userDao().updateUser(mom.copy(familyId = ""))
        db.recurringScheduleDao().upsert(each.copy(
            assignedToUserId = dad.id, assignedToUserName = dad.name, assignmentMode = RecurringAssignmentMode.SHARED
        ))
        assertTrue(current().canBeManagedBy(dad, members()))
        assertEquals(RecurringResult.PAUSED, schedules.setActive(dad, each.id, false))
        assertEquals(dad.id, current().createdByUserId)
        assertEquals("", current().assignedToUserId)
        assertEquals(RecurringAssignmentMode.SHARED, current().assignmentMode)
    }

    @Test fun departedDedicatedFixedSchedule_normalizesOnEditorAndResume() = runBlocking<Unit> {
        val fixedGhost = each.copy(
            id = "fixed-ghost", createdByUserId = dad.id, isActive = false,
            assignedToUserId = "ghost", assignedToUserName = "Người cũ",
            assignmentMode = RecurringAssignmentMode.EACH_MEMBER,
            selectedAssigneeIds = listOf(dad.id, na.id)
        )
        db.recurringScheduleDao().upsert(fixedGhost)

        val editorInitial = prepareRecurringEditor(fixedGhost, members(), dad.id).initial!!
        assertEquals("", editorInitial.assignedToUserId)
        assertEquals(RecurringAssignmentMode.SHARED, editorInitial.assignmentMode)
        assertTrue(editorInitial.selectedAssigneeIds.isEmpty())

        assertEquals(RecurringResult.RESUMED, schedules.setActive(dad, fixedGhost.id, true))
        val resumed = db.recurringScheduleDao().getById(fixedGhost.id)!!
        assertTrue(resumed.isActive)
        assertEquals("", resumed.assignedToUserId)
        assertEquals("", resumed.assignedToUserName)
        assertEquals(RecurringAssignmentMode.SHARED, resumed.assignmentMode)
        assertTrue(resumed.selectedAssigneeIds.isEmpty())

        val generatedTask = db.taskDao().getTasksByFamily("f").first().single()
        assertEquals(fixedGhost.taskIdFor(day), generatedTask.id)
        assertTrue(generatedTask.openToAll)
        assertEquals("", generatedTask.assignedToUserId)
    }

    @Test fun departedDedicatedFixedSchedule_normalizesOnDirectGeneration() = runBlocking<Unit> {
        val activeFixedGhost = each.copy(
            id = "active-fixed-ghost", createdByUserId = dad.id, isActive = true,
            assignedToUserId = "ghost", assignedToUserName = "Người cũ",
            assignmentMode = RecurringAssignmentMode.EACH_MEMBER,
            selectedAssigneeIds = listOf(dad.id, na.id)
        )
        db.recurringScheduleDao().upsert(activeFixedGhost)

        assertEquals(1, schedules.generateDueTasks())
        val persisted = db.recurringScheduleDao().getById(activeFixedGhost.id)!!
        assertTrue(persisted.isActive)
        assertEquals("", persisted.assignedToUserId)
        assertEquals("", persisted.assignedToUserName)
        assertEquals(RecurringAssignmentMode.SHARED, persisted.assignmentMode)
        assertTrue(persisted.selectedAssigneeIds.isEmpty())

        val generatedTask = db.taskDao().getTasksByFamily("f").first().single()
        assertEquals(activeFixedGhost.taskIdFor(day), generatedTask.id)
        assertTrue(generatedTask.openToAll)
        assertEquals("", generatedTask.assignedToUserId)
    }

    @Test fun activeMemberDeparture_resetsLegacyFixedScheduleToShared() = runBlocking<Unit> {
        val naFixed = each.copy(
            id = "na-fixed-legacy", createdByUserId = dad.id, isActive = true,
            assignedToUserId = na.id, assignedToUserName = na.name,
            assignmentMode = RecurringAssignmentMode.EACH_MEMBER,
            selectedAssigneeIds = listOf(dad.id, na.id)
        )
        val naFlex = naFixed.copy(
            id = "na-flex-legacy", taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 3
        )
        db.recurringScheduleDao().upsert(naFixed)
        db.recurringScheduleDao().upsert(naFlex)

        assertTrue(families.leaveFamily(na.id) is FamilyResult.Success)
        val releasedFixed = db.recurringScheduleDao().getById(naFixed.id)!!
        assertTrue(releasedFixed.isActive)
        assertEquals("", releasedFixed.assignedToUserId)
        assertEquals("", releasedFixed.assignedToUserName)
        assertEquals(RecurringAssignmentMode.SHARED, releasedFixed.assignmentMode)
        assertTrue(releasedFixed.selectedAssigneeIds.isEmpty())

        val releasedFlex = db.recurringScheduleDao().getById(naFlex.id)!!
        assertFalse(releasedFlex.isActive)
        assertEquals(na.id, releasedFlex.assignedToUserId)
        assertEquals(RecurringAssignmentMode.SHARED, releasedFlex.assignmentMode)
        assertTrue(releasedFlex.selectedAssigneeIds.isEmpty())
    }

    @Test fun departedDedicatedFlexibleSchedule_rejectsResumeAndAutoPausesOnGeneration() = runBlocking<Unit> {
        val flexGhost = each.copy(
            id = "flex-ghost", createdByUserId = dad.id, isActive = false,
            assignedToUserId = "ghost", assignedToUserName = "Người cũ",
            assignmentMode = RecurringAssignmentMode.SHARED,
            taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 3
        )
        db.recurringScheduleDao().upsert(flexGhost)
        assertEquals(RecurringResult.INVALID_ASSIGNEE, schedules.setActive(dad, flexGhost.id, true))
        assertEquals("ghost", db.recurringScheduleDao().getById(flexGhost.id)!!.assignedToUserId)

        db.recurringScheduleDao().upsert(flexGhost.copy(isActive = true))
        assertEquals(0, schedules.generateDueTasks())
        val paused = db.recurringScheduleDao().getById(flexGhost.id)!!
        assertFalse(paused.isActive)
        assertEquals("ghost", paused.assignedToUserId)
        assertTrue(db.taskDao().getTasksByFamily("f").first().isEmpty())
    }

    @Test fun editingUnreconciledInvalidFlexibleSchedule_preservesPausedStateUntilResumed() = runBlocking<Unit> {
        val monday = LocalDate.of(2026, 11, 9)
        schedules.clock = Clock.fixed(monday.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val departedFlex = each.copy(
            id = "active-departed-flex", createdByUserId = dad.id, isActive = true,
            assignedToUserId = "ghost", assignedToUserName = "Người cũ",
            assignmentMode = RecurringAssignmentMode.EACH_MEMBER,
            selectedAssigneeIds = listOf(dad.id, na.id),
            taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 3
        )
        val impossibleFlex = each.copy(
            id = "active-impossible-flex", createdByUserId = dad.id, isActive = true,
            assignedToUserId = na.id, assignedToUserName = na.name,
            assignmentMode = RecurringAssignmentMode.SHARED,
            dueMinuteOfDay = 0, taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 7
        )
        db.recurringScheduleDao().upsert(departedFlex)
        db.recurringScheduleDao().upsert(impossibleFlex)

        val fixedInput = RecurringScheduleInput(
            title = "Đọc sách", description = "", assigneeId = na.id, priority = TaskPriority.MEDIUM,
            points = 20, repeatType = RepeatType.WEEKLY, daysOfWeekMask = 0, dueMinuteOfDay = 1200,
            assignmentMode = RecurringAssignmentMode.SHARED, taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 3
        )
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(dad, departedFlex.id, fixedInput))
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(dad, impossibleFlex.id, fixedInput.copy(dueMinuteOfDay = 0, targetCount = 6)))

        val savedDeparted = db.recurringScheduleDao().getById(departedFlex.id)!!
        val savedImpossible = db.recurringScheduleDao().getById(impossibleFlex.id)!!
        assertFalse(savedDeparted.isActive)
        assertFalse(savedImpossible.isActive)
        assertTrue(db.taskDao().getTasksByFamily("f").first().isEmpty())

        // Chỉ sau khi bật lại tường minh mới sinh việc.
        assertEquals(RecurringResult.RESUMED, schedules.setActive(dad, departedFlex.id, true))
        assertEquals(1, db.taskDao().getTasksByFamily("f").first().size)

        // Các cấu hình linh hoạt không hợp lệ khác (targetCount <= 1 hoặc chế độ SHARED) cũng tự tạm dừng và bị từ chối khi bật lại.
        val lowTargetFlex = impossibleFlex.copy(id = "low-target-flex", targetCount = 1, dueMinuteOfDay = 1200, isActive = true)
        val sharedFlex = impossibleFlex.copy(
            id = "shared-flex", assignedToUserId = "", assignedToUserName = "",
            assignmentMode = RecurringAssignmentMode.SHARED, targetCount = 3, dueMinuteOfDay = 1200, isActive = true
        )
        db.recurringScheduleDao().upsert(lowTargetFlex)
        db.recurringScheduleDao().upsert(sharedFlex)
        assertFalse(lowTargetFlex.displayForMembers(members()).isActive)
        assertFalse(sharedFlex.displayForMembers(members()).isActive)
        assertEquals(RecurringResult.INVALID_CONFIGURATION, schedules.setActive(dad, lowTargetFlex.id, true))
        assertEquals(RecurringResult.INVALID_CONFIGURATION, schedules.setActive(dad, sharedFlex.id, true))
        assertEquals(0, schedules.generateDueTasks())
        assertFalse(db.recurringScheduleDao().getById(lowTargetFlex.id)!!.isActive)
        assertFalse(db.recurringScheduleDao().getById(sharedFlex.id)!!.isActive)
    }
}
