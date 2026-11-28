package com.family.taskmanager

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.room.Room
import com.family.taskmanager.data.local.AppDatabase
import com.family.taskmanager.data.model.*
import com.family.taskmanager.data.repository.*
import com.family.taskmanager.data.service.*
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
class FlexibleSubmissionQueueTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TaskRepository
    private lateinit var families: FamilyRepository
    private val mom = User("mom", "Mom", "m@test", role = UserRole.ADMIN, familyId = "f")
    private val na = User("na", "Na", "n@test", familyId = "f")
    private val bin = User("bin", "Bin", "b@test", familyId = "f")
    private val monday = LocalDate.of(2099, 6, 1)
        .with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    private fun now(day: Int) = monday.plusDays(day.toLong()).atTime(12, 0).toInstant(ZoneOffset.UTC)
    private fun at(day: Int) { repo.clock = Clock.fixed(now(day), ZoneOffset.UTC) }
    private suspend fun fresh() = db.taskDao().getTaskById("goal")!!
    private suspend fun rows() = db.taskSubmissionDao().getForTask("goal")
    private suspend fun create(target: Int = 7) {
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(Task("goal", "Read", familyId = "f",
            assignedToUserId = na.id, createdByUserId = mom.id, points = 10,
            taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = target,
            deadlineTimestamp = monday.plusDays(6).atTime(20, 0).toInstant(ZoneOffset.UTC).toEpochMilli()), mom))
    }
    private suspend fun submit(day: Int, worker: User = na) {
        at(day)
        assertEquals(TaskActionResult.SUCCESS, repo.submitTaskProof("goal", "day-$day.jpg", "Day $day", worker))
    }

    @Before fun setup() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        db.familyDao().insertFamily(FamilyGroup("f", "Family", "123456", mom.id))
        listOf(mom, na, bin).forEach { db.userDao().insertUser(it) }
        val push = PushNotificationService(context, NotificationPreferences(context).also { it.setEnabled(false) })
        val notifications = NotificationRepository(db.notificationDao(), push)
        repo = TaskRepository(context, db, db.taskDao(), db.userDao(), db.notificationDao(), db.taskReactionDao(), push)
        families = FamilyRepository(db, db.familyDao(), db.userDao(), RewardRepository(context, db, db.rewardDao(), notifications))
        at(0)
    }
    @After fun cleanup() { db.close() }

    @Test fun sevenDailyProofsBeforeAnyReview_delayedOutOfOrderReviewsAwardExactlyOnce() = runBlocking<Unit> {
        create()
        submit(0)
        val mondaySnapshot = fresh()
        assertEquals(TaskActionResult.DAILY_LIMIT_REACHED, repo.submitTaskProof("goal", "extra.jpg", "", na))
        for (day in 1..6) submit(day)
        assertEquals(7, fresh().pendingSubmissionCount)
        assertEquals(0, fresh().unsubmittedCount)
        assertEquals(0, fresh().completedCount)
        assertFalse(fresh().isOverdue(now(8).toEpochMilli()))
        val pending = rows()
        assertEquals((0..6).map { monday.plusDays(it.toLong()).toEpochDay() }, pending.map { it.workEpochDay })
        assertEquals((0..6).map { "day-$it.jpg" }, pending.map { it.proofImageUrl })
        assertEquals((0..6).map { "Day $it" }, pending.map { it.proofNote })
        assertEquals(0, db.userDao().getUserByIdSync(na.id)!!.points)
        at(8)
        assertEquals(TaskActionResult.INVALID_STATE, repo.submitTaskProof("goal", "extra.jpg", "", na))
        // Viewing Monday before the later submissions must still review Monday, not the latest photo.
        assertEquals(TaskActionResult.SUCCESS, repo.approveTask(mondaySnapshot, mom))
        for (submission in pending.drop(1).reversed()) {
            val snapshot = submission.asReviewTask(fresh())
            assertEquals(TaskActionResult.SUCCESS, repo.approveTask(snapshot, mom))
            assertEquals(TaskActionResult.INVALID_STATE, repo.approveTask(snapshot, mom))
        }
        assertEquals(TaskActionResult.INVALID_STATE, repo.approveTask(mondaySnapshot, mom))
        assertEquals(TaskStatus.COMPLETED, fresh().status)
        assertEquals(7, fresh().completedCount)
        assertEquals(0, fresh().pendingSubmissionCount)
        assertTrue(rows().all { it.status == SubmissionStatus.APPROVED && it.reviewedBy == mom.id })
        assertEquals(70, db.userDao().getUserByIdSync(na.id)!!.points)
        val awards = db.taskApprovalDao().getByFamily("f")
        assertEquals(7, awards.size)
        assertEquals(pending.map { it.workEpochDay }.toSet(), awards.map { it.workEpochDay }.toSet())
    }

    @Test fun rejectingOneDayKeepsOtherProofs_andAllowsReplacementWithoutStaleReview() = runBlocking<Unit> {
        create(3)
        (0..2).forEach { submit(it) }
        val pending = rows()
        val rejected = pending[1].asReviewTask(fresh())
        assertEquals(TaskActionResult.SUCCESS, repo.rejectTask(rejected, mom))
        assertEquals(2, fresh().pendingSubmissionCount)
        assertEquals(TaskStatus.PENDING_APPROVAL, fresh().status)
        at(1) // A rejected round can be corrected on the same date.
        assertEquals(TaskActionResult.SUCCESS, repo.submitTaskProof("goal", "day-1.jpg", "Replacement", na))
        assertEquals(TaskActionResult.INVALID_STATE, repo.approveTask(rejected, mom))
        assertEquals(TaskActionResult.DAILY_LIMIT_REACHED, repo.submitTaskProof("goal", "duplicate.jpg", "", na))
        val replacement = rows().last()
        assertTrue(replacement.revision > pending.last().revision)
        listOf(pending[2], replacement, pending[0]).forEach {
            assertEquals(TaskActionResult.SUCCESS, repo.approveTask(it.asReviewTask(fresh()), mom))
        }
        assertEquals(3, fresh().completedCount)
        assertEquals(30, db.userDao().getUserByIdSync(na.id)!!.points)
        assertEquals(SubmissionStatus.REJECTED, rows()[1].status)
    }

    @Test fun receiptFailureRollsBackOnlyTheReview_andRetryAwardsOnce() = runBlocking<Unit> {
        create(3)
        submit(0); submit(1)
        val before = fresh()
        val submissions = rows()
        val snapshot = submissions.last().asReviewTask(before)
        val inbox = db.notificationDao().getNotificationsByUser(na.id).first()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_award BEFORE INSERT ON task_approvals BEGIN SELECT RAISE(ABORT, 'test'); END")
        try { repo.approveTask(snapshot, mom); fail("Expected SQLite failure") } catch (_: SQLiteException) {}
        assertEquals(before, fresh())
        assertEquals(submissions, rows())
        assertEquals(inbox, db.notificationDao().getNotificationsByUser(na.id).first())
        assertEquals(0, db.userDao().getUserByIdSync(na.id)!!.points)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_award")
        assertEquals(TaskActionResult.SUCCESS, repo.approveTask(snapshot, mom))
        assertEquals(TaskActionResult.INVALID_STATE, repo.approveTask(snapshot, mom))
        assertEquals(1, fresh().pendingSubmissionCount)
        assertEquals(10, db.userDao().getUserByIdSync(na.id)!!.points)
    }

    @Test fun failedSubmissionDoesNotConsumeItsDate_orOverwriteEarlierProof() = runBlocking<Unit> {
        create(3); submit(0)
        val before = fresh()
        val submissions = rows()
        at(1)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_inbox BEFORE INSERT ON notifications BEGIN SELECT RAISE(ABORT, 'test'); END")
        try { repo.submitTaskProof("goal", "tuesday.jpg", "", na); fail("Expected SQLite failure") }
        catch (_: SQLiteException) {}
        assertEquals(before, fresh())
        assertEquals(submissions, rows())
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_inbox")
        assertEquals(TaskActionResult.SUCCESS, repo.submitTaskProof("goal", "tuesday.jpg", "", na))
        assertEquals(2, rows().size)
        assertEquals(submissions.first(), rows().first())
    }

    @Test fun departureCancelsOldPendingProofs_replacementCannotInheritTheirAwards() = runBlocking<Unit> {
        create(3); submit(0); submit(1)
        val stale = rows().first().asReviewTask(fresh())
        assertTrue(families.leaveFamily(na.id) is FamilyResult.Success)
        assertEquals(0, fresh().pendingSubmissionCount)
        assertTrue(rows().all { it.status == SubmissionStatus.CANCELLED })
        assertEquals(TaskActionResult.SUCCESS, repo.startTask("goal", bin))
        assertEquals(TaskActionResult.INVALID_STATE, repo.approveTask(stale, mom))
        submit(1, bin)
        val next = rows().last()
        assertEquals(bin.id, next.userId)
        assertEquals(TaskActionResult.SUCCESS, repo.approveTask(next.asReviewTask(fresh()), mom))
        assertEquals(0, db.userDao().getUserByIdSync(na.id)!!.points)
        assertEquals(10, db.userDao().getUserByIdSync(bin.id)!!.points)
        assertEquals(TaskActionResult.SUCCESS, repo.cancelTask("goal", mom))
        assertTrue(rows().isEmpty())
        assertEquals(bin.id, db.taskApprovalDao().getByFamily("f").single().userId)
    }

    @Test fun pendingProofsKeepRemindersForMissingDays_onlyUntilEnoughProofsAreSubmitted() = runBlocking<Unit> {
        create(3); submit(0)
        val task = fresh()
        val store = DeadlineReminderStore(RuntimeEnvironment.getApplication(), db,
            NotificationPreferences(RuntimeEnvironment.getApplication()))
        assertNotNull(DeadlineReminderPlanner.nextReminderFor(task, now(0).toEpochMilli(), { false }))
        assertTrue(store.currentPlans(now(0).toEpochMilli()).any { it.first.id == task.id })
        assertTrue(task.isOverdue(now(8).toEpochMilli()))
        submit(1); submit(2)
        assertNull(DeadlineReminderPlanner.nextReminderFor(fresh(), now(2).toEpochMilli(), { false }))
        assertTrue(store.currentPlans(now(2).toEpochMilli()).isEmpty())
    }

    @Test fun reviewChecksCurrentMembershipAndExactSubmission_andFixedTasksStillHaveOneProofSlot() = runBlocking<Unit> {
        create(3); submit(0); submit(1)
        val snapshot = rows().last().asReviewTask(fresh())
        assertEquals(TaskActionResult.NOT_ALLOWED, repo.approveTask(snapshot, na))
        assertEquals(TaskActionResult.INVALID_STATE, repo.approveTask(snapshot.copy(proofImageUrl = "wrong.jpg"), mom))
        assertEquals(TaskActionResult.INVALID_STATE, repo.rejectTask(snapshot.copy(proofSubmittedEpochDay = -1), mom))
        db.userDao().updateUser(mom.copy(familyId = "other"))
        assertEquals(TaskActionResult.NOT_ALLOWED, repo.approveTask(snapshot, mom))
        db.userDao().updateUser(mom)
        val fixed = Task("fixed", "One time", familyId = "f", assignedToUserId = na.id, createdByUserId = mom.id)
        assertEquals(TaskActionResult.SUCCESS, repo.createTask(fixed, mom))
        assertEquals(TaskActionResult.SUCCESS, repo.submitTaskProof("fixed", "one.jpg", "", na))
        at(2)
        assertEquals(TaskActionResult.INVALID_STATE, repo.submitTaskProof("fixed", "two.jpg", "", na))
        val proof = db.taskDao().getTaskById("fixed")!!
        assertEquals(TaskActionResult.SUCCESS, repo.approveTask(proof, mom))
        assertEquals(TaskActionResult.INVALID_STATE, repo.approveTask(proof, mom))
        assertTrue(db.taskSubmissionDao().getForTask("fixed").isEmpty())
    }
}
