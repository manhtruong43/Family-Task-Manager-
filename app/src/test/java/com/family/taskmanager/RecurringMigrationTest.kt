package com.family.taskmanager

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.family.taskmanager.data.local.AppDatabase
import com.family.taskmanager.data.local.AppMigrations
import com.family.taskmanager.data.model.RecurringAssignmentMode
import com.family.taskmanager.data.model.RecurringCreationRequest
import com.family.taskmanager.data.model.TaskStatus
import com.family.taskmanager.data.repository.NotificationRepository
import com.family.taskmanager.data.repository.RecurringScheduleRepository
import com.family.taskmanager.data.repository.TaskRepository
import com.family.taskmanager.data.repository.TaskActionResult
import com.family.taskmanager.data.service.NotificationPreferences
import com.family.taskmanager.data.service.PushNotificationService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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

/** Fixture trên đĩa từ schema cũ đã commit; Room phải chạy migration và validate schema hiện tại. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RecurringMigrationTest {
    private lateinit var context: Context
    // Robolectric đã cô lập thư mục theo bài test; tên ngắn tránh giới hạn đường dẫn SQLite trên Windows.
    private val databaseName = "m67.db"
    private var room: AppDatabase? = null
    private val day = LocalDate.of(2026, 11, 12)
    private val family = "migration-family"

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
    }

    @After fun cleanup() {
        room?.close()
        context.deleteDatabase(databaseName)
    }

    private fun openRoom(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(*AppMigrations.ALL)
            .allowMainThreadQueries()
            .build().also { room = it }

    @Test fun migrate6toLatest_preservesOccurrences() = runBlocking<Unit> {
        createFixture(6)
        assertTrue(context.getDatabasePath(databaseName).isFile)
        var db = openRoom()
        assertEquals(13, db.openHelper.writableDatabase.version) // upgrade + Room validation

        // Đóng/mở lại để kiểm tra cả identity/schema của DB đã được nâng cấp.
        db.close()
        room = null
        db = openRoom()
        assertEquals(13, db.openHelper.writableDatabase.version)
        val schedules = db.recurringScheduleDao().observeByFamily(family).first()
        assertEquals(2, schedules.size)
        assertTrue(schedules.all { it.assignmentMode == RecurringAssignmentMode.SHARED })
        assertTrue(schedules.all { it.lastGeneratedEpochDay == day.toEpochDay() })
        val dedicated = schedules.single { it.id == "legacy-na" }
        assertEquals("na", dedicated.assignedToUserId)
        assertEquals("Na", dedicated.assignedToUserName)
        assertEquals(17, dedicated.points)

        val oldSharedId = "rec_legacy-shared_" + day.toEpochDay()
        val oldDedicatedId = "rec_legacy-na_" + day.toEpochDay()
        val sharedProgress = db.taskDao().getTaskById(oldSharedId)!!
        val dedicatedProgress = db.taskDao().getTaskById(oldDedicatedId)!!
        assertEquals(TaskStatus.PENDING_APPROVAL, sharedProgress.status)
        assertEquals("shared-proof.jpg", sharedProgress.proofImageUrl)
        assertEquals(2, sharedProgress.submissionRevision)
        assertEquals(TaskStatus.IN_PROGRESS, dedicatedProgress.status)
        assertEquals(42, db.userDao().getUserByIdSync("na")!!.points)

        val preferences = NotificationPreferences(context).also { it.setEnabled(false) }
        val repository = RecurringScheduleRepository(
            context, db, NotificationRepository(db.notificationDao(), PushNotificationService(context, preferences))
        )
        repository.clock = Clock.fixed(day.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        assertEquals(0, repository.generateDueTasks())
        assertEquals(2, db.taskDao().getTasksByFamily(family).first().size)
        assertEquals(sharedProgress, db.taskDao().getTaskById(oldSharedId))
        assertEquals(dedicatedProgress, db.taskDao().getTaskById(oldDedicatedId))

        repository.clock = Clock.fixed(day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        assertEquals(2, repository.generateDueTasks()) // Một việc chung + một việc giao Na, không mở rộng thành EACH_MEMBER.
        assertEquals(0, repository.generateDueTasks())
        val newTasks = db.taskDao().getTasksByFamily(family).first()
            .filter { it.id != oldSharedId && it.id != oldDedicatedId }
        assertEquals(2, newTasks.size)
        assertEquals(1, newTasks.count { it.openToAll && it.assignedToUserId.isEmpty() })
        assertEquals(1, newTasks.count { !it.openToAll && it.assignedToUserId == "na" })
        assertTrue(newTasks.all { it.status == TaskStatus.TODO && it.proofImageUrl.isEmpty() })
        assertEquals(sharedProgress, db.taskDao().getTaskById(oldSharedId))
        assertEquals(dedicatedProgress, db.taskDao().getTaskById(oldDedicatedId))
    }

    @Test fun migrate7to8_keepsData() = runBlocking<Unit> {
        createFixture(7)
        var db = openRoom()
        assertEquals(13, db.openHelper.writableDatabase.version)
        val schedules = db.recurringScheduleDao().getByFamilyOnce(family)
        val tasks = db.taskDao().getTasksByFamily(family).first().sortedBy { it.id }
        assertEquals(2, schedules.size)
        assertEquals(RecurringAssignmentMode.EACH_MEMBER, schedules.single { it.id == "legacy-shared" }.assignmentMode)
        assertEquals(RecurringAssignmentMode.SHARED, schedules.single { it.id == "legacy-na" }.assignmentMode)
        assertTrue(schedules.all { it.lastGeneratedEpochDay == day.toEpochDay() })
        assertEquals(2, tasks.size)
        assertEquals(TaskStatus.PENDING_APPROVAL, tasks.single { it.assignedToUserId == "na" && it.openToAll }.status)
        assertEquals(42, db.userDao().getUserByIdSync("na")!!.points)
        val receipt = RecurringCreationRequest("request", "mom", family, "legacy-shared")
        assertNull(db.recurringScheduleDao().getCreationRequest(receipt.requestId))
        db.recurringScheduleDao().insertCreationRequest(receipt)

        db.close()
        room = null
        db = openRoom()
        assertEquals(receipt, db.recurringScheduleDao().getCreationRequest(receipt.requestId))
        assertEquals(schedules, db.recurringScheduleDao().getByFamilyOnce(family))
        assertEquals(tasks, db.taskDao().getTasksByFamily(family).first().sortedBy { it.id })
        db.familyDao().deleteFamily(family)
        assertNull(db.recurringScheduleDao().getCreationRequest(receipt.requestId))
    }

    @Test fun migrate8to9_keepsDataAndSetsFlexibleAndReminderDefaults() = runBlocking<Unit> {
        createFixture(8)
        val db = openRoom()
        assertEquals(13, db.openHelper.writableDatabase.version)
        val schedules = db.recurringScheduleDao().getByFamilyOnce(family)
        val tasks = db.taskDao().getTasksByFamily(family).first()
        assertEquals(2, schedules.size)
        assertTrue(schedules.all { it.reminderLeadMinutes == 30 })
        assertEquals(2, tasks.size)
        assertTrue(tasks.all { it.taskMode == com.family.taskmanager.data.model.TaskMode.FIXED })
        assertTrue(tasks.all { it.targetCount == 1 && it.completedCount == 0 && it.reminderLeadMinutes == 30 })
    }

    @Test fun migrate9to10_keepsExactFixedPointsAndMarksOlderFlexiblePointsAsEstimates() = runBlocking<Unit> {
        createFixture(9) { old ->
            old.execSQL("UPDATE tasks SET status = 'COMPLETED' WHERE openToAll = 1")
            old.execSQL("UPDATE tasks SET taskMode = 'FLEXIBLE_WEEKLY', targetCount = 3, completedCount = 2, status = 'TODO' WHERE openToAll = 0")
            old.execSQL("UPDATE users SET points = 51 WHERE id = 'na'")
        }
        var db = openRoom()
        assertEquals(13, db.openHelper.writableDatabase.version) // production migration + Room validation
        val tasks = db.taskDao().getTasksByFamily(family).first().sortedBy { it.id }
        val awards = db.taskApprovalDao().getByFamily(family).sortedBy { it.taskId }
        assertEquals(2, awards.size)
        assertEquals(17, awards.single { !it.legacyEstimate }.points)
        assertEquals(34, awards.single { it.legacyEstimate }.points)
        assertEquals(2, awards.single { it.legacyEstimate }.approvedRounds)
        assertEquals(2, tasks.single { !it.openToAll }.completedCount)
        assertEquals(51, db.userDao().getUserByIdSync("na")!!.points)
        val schedules = db.recurringScheduleDao().getByFamilyOnce(family)
        db.close()
        room = null
        db = openRoom()
        assertEquals(tasks, db.taskDao().getTasksByFamily(family).first().sortedBy { it.id })
        assertEquals(awards, db.taskApprovalDao().getByFamily(family).sortedBy { it.taskId })
        assertEquals(schedules, db.recurringScheduleDao().getByFamilyOnce(family))
        assertEquals(51, db.userDao().getUserByIdSync("na")!!.points)
    }

    @Test fun migrate9to10_repairsUnfinishedSharedFlexibleGoalWithoutAwardingAgain() = runBlocking<Unit> {
        createFixture(9) { old ->
            old.execSQL("UPDATE tasks SET taskMode = 'FLEXIBLE_WEEKLY', targetCount = 3, completedCount = 1 WHERE openToAll = 1")
            old.execSQL("UPDATE users SET points = 17 WHERE id = 'na'")
        }
        val db = openRoom()
        val flexible = db.taskDao().getTasksByFamily(family).first().single { it.isFlexibleWeekly }
        assertEquals(0, flexible.completedCount)
        assertEquals("na", flexible.assignedToUserId)
        assertFalse(flexible.openToAll)
        // Giữ bài nộp đang chờ duyệt khi nâng cấp; chỉ tách lại bộ đếm theo từng người.
        assertEquals(TaskStatus.PENDING_APPROVAL, flexible.status)
        assertEquals("shared-proof.jpg", flexible.proofImageUrl)
        assertEquals(17, db.taskApprovalDao().getByFamily(family).single().points)
        assertTrue(db.taskApprovalDao().getByFamily(family).single().legacyEstimate)
        assertEquals("", db.taskApprovalDao().getByFamily(family).single().userId) // Không gán tổng điểm chung cho người nộp cuối.
        assertEquals(17, db.userDao().getUserByIdSync("na")!!.points)
        assertTrue(db.recurringScheduleDao().getByFamilyOnce(family).all { it.lastGeneratedEpochDay == day.toEpochDay() })
        val prefs = NotificationPreferences(context).also { it.setEnabled(false) }
        val repository = TaskRepository(context, db, db.taskDao(), db.userDao(), db.notificationDao(),
            db.taskReactionDao(), PushNotificationService(context, prefs))
        val reviewer = db.userDao().getUserByIdSync("mom")!!
        assertEquals(TaskActionResult.SUCCESS, repository.approveTask(flexible, reviewer))
        assertEquals(1, db.taskDao().getTaskById(flexible.id)!!.completedCount)
        assertEquals(34, db.userDao().getUserByIdSync("na")!!.points)
        assertEquals(17, db.taskApprovalDao().getByFamily(family).single { !it.legacyEstimate }.points)
        assertEquals(TaskActionResult.INVALID_STATE, repository.approveTask(flexible, reviewer))
    }

    @Test fun migrate10to11_preservesAwardsAndCreatesDurableReminderReceipts() = runBlocking<Unit> {
        val taskId = "rec_legacy-na_" + day.toEpochDay()
        createFixture(10) { old ->
            old.row("task_approvals", "taskId" to taskId, "submissionRevision" to 1,
                "familyId" to family, "userId" to "na", "points" to 17,
                "taskCreatedAt" to 1000L, "approvedAt" to 2000L, "approvedRounds" to 1, "legacyEstimate" to 0)
            old.execSQL("UPDATE tasks SET taskMode = 'FLEXIBLE_WEEKLY', targetCount = 3, assignedToUserId = '', " +
                "assignedToUserName = '', status = 'TODO' WHERE openToAll = 1")
        }
        var db = openRoom()
        assertEquals(13, db.openHelper.writableDatabase.version)
        assertEquals(42, db.userDao().getUserByIdSync("na")!!.points)
        val award = db.taskApprovalDao().getByFamily(family).single()
        assertEquals("Na", award.workerName)
        assertEquals(17, award.points)
        val dedicated = db.taskDao().getTaskById(taskId)!!
        assertEquals(0L, dedicated.reminderGeneration)
        assertEquals(1L, db.taskDao().getTasksByFamily(family).first().single { it.assignedToUserId.isBlank() }.reminderGeneration)
        val receipt = com.family.taskmanager.data.model.DeadlineReminderReceipt(
            taskId, dedicated.deadlineTimestamp, 0, "fixed_30"
        )
        db.deadlineReminderDao().insert(listOf(receipt))
        db.close()
        room = null
        db = openRoom()
        assertEquals(listOf(receipt), db.deadlineReminderDao().getAll())
        assertEquals(award, db.taskApprovalDao().getByFamily(family).single())
        db.taskDao().deleteTask(dedicated)
        assertTrue(db.deadlineReminderDao().getAll().isEmpty())
        assertEquals(award, db.taskApprovalDao().getByFamily(family).single())
    }

    @Test fun migrate11to12_preservesDataAndDoesNotInventWorkDaysOrRepeatModes() = runBlocking<Unit> {
        val taskId = "rec_legacy-na_" + day.toEpochDay()
        createFixture(11) { old ->
            old.row("task_approvals", "taskId" to taskId, "submissionRevision" to 1,
                "familyId" to family, "userId" to "na", "points" to 17,
                "taskCreatedAt" to 1000L, "approvedAt" to 2000L, "workerName" to "Na")
        }
        var db = openRoom()
        assertEquals(13, db.openHelper.writableDatabase.version)
        val tasks = db.taskDao().getTasksByFamily(family).first()
        val schedules = db.recurringScheduleDao().getByFamilyOnce(family)
        val awards = db.taskApprovalDao().getByFamily(family)
        assertTrue(tasks.all { it.proofSubmittedEpochDay == -1L })
        assertTrue(schedules.all { !it.isFlexibleWeekly && it.targetCount == 1 && it.selectedAssigneeIds.isEmpty() })
        assertTrue(schedules.all { it.lastGeneratedEpochDay == day.toEpochDay() })
        assertEquals(-1L, awards.single().workEpochDay)
        assertEquals(42, db.userDao().getUserByIdSync("na")!!.points)
        db.close()
        room = null
        db = openRoom()
        assertEquals(tasks, db.taskDao().getTasksByFamily(family).first())
        assertEquals(schedules, db.recurringScheduleDao().getByFamilyOnce(family))
        assertEquals(awards, db.taskApprovalDao().getByFamily(family))
    }

    @Test fun legacyPendingProofKeepsUnknownWorkDay_andDoesNotConsumeToday() = runBlocking<Unit> {
        val taskId = "rec_legacy-shared_" + day.toEpochDay()
        val deadline = System.currentTimeMillis() + 7 * 86_400_000L
        createFixture(11) { old ->
            old.execSQL("UPDATE tasks SET taskMode = 'FLEXIBLE_WEEKLY', targetCount = 3, openToAll = 0, " +
                "deadlineTimestamp = $deadline WHERE id = '$taskId'")
        }
        var db = openRoom()
        val pending = db.taskDao().getTaskById(taskId)!!
        assertEquals(-1L, pending.proofSubmittedEpochDay)
        val prefs = NotificationPreferences(context).also { it.setEnabled(false) }
        val repository = TaskRepository(context, db, db.taskDao(), db.userDao(), db.notificationDao(),
            db.taskReactionDao(), PushNotificationService(context, prefs))
        val parent = db.userDao().getUserByIdSync("mom")!!
        val worker = db.userDao().getUserByIdSync("na")!!
        assertEquals(TaskActionResult.SUCCESS, repository.approveTask(pending, parent))
        assertEquals(-1L, db.taskApprovalDao().getByFamily(family).single().workEpochDay)
        assertEquals(TaskActionResult.SUCCESS, repository.submitTaskProof(taskId, "today.jpg", "", worker))
        val todayPending = db.taskDao().getTaskById(taskId)!!
        assertTrue(todayPending.proofSubmittedEpochDay >= 0)
        assertEquals(TaskActionResult.SUCCESS, repository.approveTask(todayPending, parent))
        assertEquals(TaskActionResult.DAILY_LIMIT_REACHED, repository.submitTaskProof(taskId, "extra.jpg", "", worker))
        val receipts = db.taskApprovalDao().getByFamily(family)
        assertEquals(setOf(-1L, todayPending.proofSubmittedEpochDay), receipts.map { it.workEpochDay }.toSet())
        assertEquals(76, db.userDao().getUserByIdSync("na")!!.points) // 42 retained + 2 x 17
        db.close()
        room = null
        db = openRoom()
        assertEquals(receipts, db.taskApprovalDao().getByFamily(family))
    }

    @Test fun migrate12to13_preservesPendingProof_andAllowsNextDateBeforeReview() = runBlocking<Unit> {
        val taskId = "rec_legacy-shared_" + day.toEpochDay()
        val monday = LocalDate.of(2099, 6, 1)
            .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        val now = monday.atTime(12, 0).toInstant(ZoneOffset.UTC)
        val deadline = monday.plusDays(6).atTime(20, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        createFixture(12) { old ->
            old.execSQL("UPDATE tasks SET taskMode = 'FLEXIBLE_WEEKLY', targetCount = 7, openToAll = 0, " +
                "proofSubmittedEpochDay = ${monday.toEpochDay()}, deadlineTimestamp = $deadline WHERE id = '$taskId'")
        }
        var db = openRoom()
        assertEquals(13, db.openHelper.writableDatabase.version)
        val migrated = db.taskSubmissionDao().getForTask(taskId).single()
        assertEquals("shared-proof.jpg", migrated.proofImageUrl)
        assertEquals(monday.toEpochDay(), migrated.workEpochDay)
        assertEquals(1, db.taskDao().getTaskById(taskId)!!.pendingSubmissionCount)
        assertEquals(42, db.userDao().getUserByIdSync("na")!!.points)
        db.close()
        room = null
        db = openRoom()
        assertEquals(migrated, db.taskSubmissionDao().getForTask(taskId).single())
        val prefs = NotificationPreferences(context).also { it.setEnabled(false) }
        val repo = TaskRepository(context, db, db.taskDao(), db.userDao(), db.notificationDao(),
            db.taskReactionDao(), PushNotificationService(context, prefs))
        repo.clock = java.time.Clock.fixed(now.plusSeconds(86_400), ZoneOffset.UTC)
        val worker = db.userDao().getUserByIdSync("na")!!
        val parent = db.userDao().getUserByIdSync("mom")!!
        assertEquals(TaskActionResult.SUCCESS, repo.submitTaskProof(taskId, "tuesday.jpg", "", worker))
        val task = db.taskDao().getTaskById(taskId)!!
        assertEquals(2, task.pendingSubmissionCount)
        assertEquals(TaskActionResult.SUCCESS, repo.approveTask(migrated.asReviewTask(task), parent))
        assertEquals(TaskActionResult.INVALID_STATE, repo.approveTask(migrated.asReviewTask(task), parent))
        assertEquals(monday.toEpochDay(), db.taskApprovalDao().getByFamily(family).single().workEpochDay)
        assertEquals(59, db.userDao().getUserByIdSync("na")!!.points)
    }

    private fun createFixture(version: Int, modify: (SQLiteDatabase) -> Unit = {}) {
        val input = javaClass.classLoader!!.getResourceAsStream(
            "com.family.taskmanager.data.local.AppDatabase/" + version + ".json"
        ) ?: error("Missing exported schema fixture")
        val schema = input.bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        assertEquals(version, schema.getInt("version"))
        val file = context.getDatabasePath(databaseName)
        file.parentFile!!.mkdirs()
        assertTrue("Fixture directory unavailable: " + file.parentFile, file.parentFile!!.isDirectory)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            val entities = schema.getJSONArray("entities")
            for (index in 0 until entities.length()) {
                val entity = entities.getJSONObject(index)
                val table = entity.getString("tableName")
                old.execSQL(entity.getString("createSql").replace('$' + "{TABLE_NAME}", table))
                val indices = entity.getJSONArray("indices")
                for (i in 0 until indices.length()) {
                    old.execSQL(indices.getJSONObject(i).getString("createSql").replace('$' + "{TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (index in 0 until setup.length()) old.execSQL(setup.getString(index))
            old.version = version
            old.rawQuery("SELECT * FROM recurring_schedules", null).use {
                assertEquals(version >= 7, it.getColumnIndex("assignmentMode") >= 0)
            }
            old.row("family_groups", "id" to family, "name" to "Nhà thử", "inviteCode" to "123456",
                "adminId" to "mom", "createdAt" to 1000L)
            for ((id, role) in listOf("mom" to "ADMIN", "dad" to "ADMIN", "na" to "MEMBER")) {
                old.row("users", "id" to id, "name" to if (id == "na") "Na" else id,
                    "email" to (id + "@example.test"), "avatarUrl" to "", "role" to role, "familyId" to family,
                    "points" to if (id == "na") 42 else 0, "isEmailVerified" to 1, "relationLabel" to "")
            }
            for ((id, assignee) in listOf("legacy-shared" to "", "legacy-na" to "na")) {
                old.row("recurring_schedules",
                    "id" to id, "familyId" to family, "title" to id, "description" to "Lịch v6",
                    "assignedToUserId" to assignee, "assignedToUserName" to if (assignee.isEmpty()) "" else "Na",
                    "priority" to "MEDIUM", "points" to 17, "repeatType" to "DAILY", "daysOfWeekMask" to 0,
                    "dueMinuteOfDay" to 1200, "isActive" to 1, "createdByUserId" to "mom", "createdAt" to 1000L,
                    "lastGeneratedEpochDay" to day.toEpochDay())
                val shared = assignee.isEmpty()
                old.row("tasks", "id" to ("rec_" + id + "_" + day.toEpochDay()), "title" to id,
                    "description" to "", "familyId" to family, "assignedToUserId" to "na", "assignedToUserName" to "Na",
                    "createdByUserId" to "mom", "priority" to "MEDIUM",
                    "status" to if (shared) "PENDING_APPROVAL" else "IN_PROGRESS", "points" to 17,
                    "deadlineTimestamp" to day.atTime(20, 0).toInstant(ZoneOffset.UTC).toEpochMilli(),
                    "proofImageUrl" to if (shared) "shared-proof.jpg" else "", "proofNote" to "",
                    "createdAt" to 1000L, "openToAll" to if (shared) 1 else 0, "submissionRevision" to if (shared) 2 else 0)
            }
            if (version >= 7) {
                old.execSQL("UPDATE recurring_schedules SET assignmentMode = 'EACH_MEMBER' WHERE id = 'legacy-shared'")
            }
            modify(old)
        }
    }

    private fun SQLiteDatabase.row(table: String, vararg pairs: Pair<String, Any>) {
        val values = ContentValues()
        for ((key, value) in pairs) {
            when (value) {
                is String -> values.put(key, value)
                is Int -> values.put(key, value)
                is Long -> values.put(key, value)
                else -> error("Unsupported fixture type")
            }
        }
        insertOrThrow(table, null, values)
    }
}
