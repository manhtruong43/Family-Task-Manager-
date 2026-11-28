package com.family.taskmanager

import android.app.Application
import androidx.room.Room
import com.family.taskmanager.data.local.AppDatabase
import com.family.taskmanager.data.model.*
import com.family.taskmanager.data.repository.*
import com.family.taskmanager.data.service.NotificationPreferences
import com.family.taskmanager.data.service.PushNotificationService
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
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ManualFlexibleDeadlineTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TaskRepository
    private val mom = User("mom", "Mom", "m@test", familyId = "f", role = UserRole.ADMIN)
    private val na = User("na", "Na", "n@test", familyId = "f")
    private val bin = User("bin", "Bin", "b@test", familyId = "f")
    private val date = LocalDate.of(2099, 6, 1)
        .with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    private fun due(days: Long, hour: Int = 0) = date.plusDays(days).atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun task(deadline: Long = due(1), target: Int = 2) = Task("manual", "Read", familyId = "f",
        createdByUserId = mom.id, assignedToUserId = na.id, deadlineTimestamp = deadline,
        taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = target)
    private suspend fun fresh() = db.taskDao().getTaskById("manual")!!
    private suspend fun edit(deadline: Long, target: Int? = null, title: String = "Read") =
        repo.updateTask("manual", title, "", na.id, TaskPriority.MEDIUM, 10, deadline, mom, targetCount = target)

    @Before fun setup() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        db.familyDao().insertFamily(FamilyGroup("f", "Family", "123456", mom.id))
        listOf(mom, na, bin).forEach { db.userDao().insertUser(it) }
        repo = TaskRepository(context, db, db.taskDao(), db.userDao(), db.notificationDao(), db.taskReactionDao(),
            PushNotificationService(context, NotificationPreferences(context).also { it.setEnabled(false) }))
        repo.clock = Clock.fixed(Instant.ofEpochMilli(due(0, 12)), ZoneOffset.UTC)
    }
    @After fun cleanup() { db.close() }

    @Test fun midnightCreationRejectsImpossibleGoals_withoutPartialBatchOrInbox() = runBlocking<Unit> {
        assertEquals(TaskActionResult.INSUFFICIENT_WORK_DAYS, repo.createTask(task(), mom))
        assertEquals(TaskActionResult.INSUFFICIENT_WORK_DAYS,
            repo.createTaskForEach(task(), listOf(na.id, bin.id), mom))
        assertTrue(db.taskDao().getTasksByFamily("f").first().isEmpty())
        assertTrue(db.notificationDao().getNotificationsByUser(na.id).first().isEmpty())
        assertTrue(db.notificationDao().getNotificationsByUser(bin.id).first().isEmpty())
        assertEquals(TaskActionResult.SUCCESS,
            repo.createTaskForEach(task(due(2)), listOf(na.id, bin.id), mom))
        assertEquals(setOf(na.id, bin.id), db.taskDao().getTasksByFamily("f").first().map { it.assignedToUserId }.toSet())
    }

    @Test fun editCountsTodayOnlyIfItHasNotAlreadyEarnedARound() = runBlocking<Unit> {
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(task(due(2, 20), 3), mom))
        assertEquals(TaskActionResult.SUCCESS, repo.submitTaskProof("manual", "proof.jpg", "", na))
        assertEquals(TaskActionResult.SUCCESS, repo.approveTask(fresh(), mom))
        val original = fresh()
        assertEquals(TaskActionResult.INSUFFICIENT_WORK_DAYS, edit(due(2, 20), 4))
        assertEquals(TaskActionResult.INSUFFICIENT_WORK_DAYS, edit(due(2), 3))
        assertEquals(original, fresh())
        // One remaining round fits tomorrow; today's credited round is excluded.
        assertEquals(TaskActionResult.SUCCESS, edit(due(1, 20), 2))
        assertEquals(2, fresh().targetCount)
    }

    @Test fun harmlessEditsKeepUnchangedOverdueGoal_butCannotIncreaseItsTarget() = runBlocking<Unit> {
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(task(due(1, 20)), mom))
        repo.clock = Clock.fixed(Instant.ofEpochMilli(due(2, 12)), ZoneOffset.UTC)
        assertEquals(TaskActionResult.SUCCESS, edit(due(1, 20), title = "Renamed overdue goal"))
        val retained = fresh()
        assertEquals(TaskActionResult.INSUFFICIENT_WORK_DAYS, edit(due(1, 20), 3))
        assertEquals(retained, fresh())
        assertEquals(TaskActionResult.SUCCESS, edit(due(3, 20), 2)) // two dates remain after extending
    }

    @Test fun delayedApprovalDoesNotConsumeTodaysCapacity() = runBlocking<Unit> {
        repo.createTask(task(due(2, 20), 3), mom)
        repo.submitTaskProof("manual", "yesterday.jpg", "", na)
        repo.clock = Clock.fixed(Instant.ofEpochMilli(due(1, 12)), ZoneOffset.UTC)
        repo.approveTask(fresh(), mom)
        assertEquals(TaskActionResult.SUCCESS, edit(due(2), 2)) // today is still unused
        assertEquals(TaskActionResult.SUCCESS, repo.submitTaskProof("manual", "today.jpg", "", na))
    }

    @Test fun singleCreationWithoutDeadlineKeepsUnlimitedCapacity() = runBlocking<Unit> {
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(task(0L, 7), mom))
        assertEquals(0L, fresh().deadlineTimestamp)
        assertEquals(7, fresh().targetCount)
    }

    @Test fun batchCreationWithoutDeadlineKeepsSeparateGoals() = runBlocking<Unit> {
        assertEquals(TaskActionResult.SUCCESS,
            repo.createTaskForEach(task(0L, 7), listOf(na.id, bin.id), mom))
        val created = db.taskDao().getTasksByFamily("f").first()
        assertEquals(setOf(na.id, bin.id), created.map { it.assignedToUserId }.toSet())
        assertTrue(created.all { it.deadlineTimestamp == 0L && it.targetCount == 7 })
    }

    @Test fun noDeadlineUpdatesAllowTargetAndAssigneeChanges_andRemovingFiniteDeadline() = runBlocking<Unit> {
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(task(0L), mom))
        assertEquals(TaskActionResult.SUCCESS, edit(0L, 7))
        assertEquals(TaskActionResult.SUCCESS, repo.updateTask("manual", "Read", "", bin.id,
            TaskPriority.MEDIUM, 10, 0L, mom))
        assertEquals(bin.id, fresh().assignedToUserId)
        assertEquals(0L, fresh().deadlineTimestamp)
        // A finite deadline must still provide enough dates.
        val unchanged = fresh()
        assertEquals(TaskActionResult.INSUFFICIENT_WORK_DAYS, repo.updateTask("manual", "Read", "", bin.id,
            TaskPriority.MEDIUM, 10, due(1), mom))
        assertEquals(unchanged, fresh())
        assertEquals(TaskActionResult.SUCCESS, repo.updateTask("manual", "Read", "", bin.id,
            TaskPriority.MEDIUM, 10, due(6, 20), mom))
        assertEquals(TaskActionResult.SUCCESS, repo.updateTask("manual", "Read", "", bin.id,
            TaskPriority.MEDIUM, 10, 0L, mom))
        assertEquals(0L, fresh().deadlineTimestamp)
    }

    @Test fun timezoneRollbackExcludesCreditedFutureDate_withoutChangingStoredDates() = runBlocking<Unit> {
        val instant = Instant.ofEpochMilli(due(0, 12))
        val ahead = ZoneOffset.ofHours(14)
        val behind = ZoneOffset.ofHours(-12)
        repo.clock = Clock.fixed(instant, ahead)
        val tuesday = instant.atZone(ahead).toLocalDate()
        assertEquals(date.plusDays(1), tuesday)
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(task(due(5), 3), mom))
        assertEquals(TaskActionResult.SUCCESS, repo.submitTaskProof("manual", "tuesday.jpg", "", na))
        assertEquals(TaskActionResult.SUCCESS, repo.approveTask(fresh(), mom))
        val original = fresh()
        val receipts = db.taskApprovalDao().getByFamily("f")
        assertEquals(tuesday.toEpochDay(), receipts.single().workEpochDay)

        // Same instant, now Monday locally: Tuesday's captured work date stays consumed.
        repo.clock = Clock.fixed(instant, behind)
        assertEquals(date, instant.atZone(behind).toLocalDate())
        val tuesdayEvening = tuesday.atTime(20, 0).toInstant(behind).toEpochMilli()
        assertEquals(TaskActionResult.INSUFFICIENT_WORK_DAYS, edit(tuesdayEvening, 3))
        assertEquals(original, fresh())
        assertEquals(receipts, db.taskApprovalDao().getByFamily("f"))

        // Monday and Wednesday fit the two remaining rounds; Tuesday must be skipped.
        val wednesdayEvening = tuesday.plusDays(1).atTime(20, 0).toInstant(behind).toEpochMilli()
        assertEquals(TaskActionResult.SUCCESS, edit(wednesdayEvening, 3))
        assertEquals(receipts, db.taskApprovalDao().getByFamily("f"))
    }

    @Test fun unknownLegacyWorkDateDoesNotConsumeFiniteCapacity() = runBlocking<Unit> {
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(task(due(3), 3), mom))
        db.taskApprovalDao().insert(TaskApproval("manual", 1, "f", na.id, 10,
            due(0), due(0, 12), workEpochDay = -1L))
        db.taskDao().updateTask(fresh().copy(completedCount = 1))
        assertEquals(TaskActionResult.SUCCESS, edit(due(2), 3))
        assertEquals(-1L, db.taskApprovalDao().getByFamily("f").single().workEpochDay)
    }

    @Test fun sevenRoundsNeedSevenUsableDates() = runBlocking<Unit> {
        assertEquals(TaskActionResult.INSUFFICIENT_WORK_DAYS, repo.createTask(task(due(6), 7), mom))
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(task(due(6, 20), 7), mom))
    }
}
