package com.family.taskmanager

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import com.family.taskmanager.data.local.AppDatabase
import com.family.taskmanager.data.model.*
import com.family.taskmanager.data.repository.*
import com.family.taskmanager.data.service.*
import com.family.taskmanager.ui.calendar.RecurringScheduleViewModel
import com.family.taskmanager.ui.home.HomeViewModel
import com.family.taskmanager.ui.task.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class OrdinaryDraftCleanupTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var db: AppDatabase
    private lateinit var home: HomeViewModel
    private lateinit var tasks: TaskRepository
    private lateinit var recurring: RecurringScheduleViewModel
    private lateinit var schedules: RecurringScheduleRepository
    private lateinit var session: UnifiedRecurringSaveSession
    private val mode = mutableStateOf(TaskCreationMode.RECURRING)
    private val entry = mutableIntStateOf(0)
    private var ordinaryResult: TaskActionResult? = null
    private var restoreCount = 0
    private val mom = User("mom", "Mom", "m@test", role = UserRole.ADMIN, familyId = "f")
    private val na = User("na", "Na", "n@test", familyId = "f")
    private val input = RecurringScheduleInput("Read", "", na.id, TaskPriority.MEDIUM, 20, RepeatType.DAILY, 0, 1200)
    private val draft = UnifiedRecurringDraft("unused", null, "Read", "", "20", TaskPriority.MEDIUM,
        listOf(na.id), RecurringAssignmentMode.SHARED, RepeatType.DAILY, 0, 1200)

    @Before fun setup() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        db.familyDao().insertFamily(FamilyGroup("f", "Family", "123456", mom.id))
        listOf(mom, na).forEach { db.userDao().insertUser(it) }
        val prefs = NotificationPreferences(context).also { it.setEnabled(false) }
        val push = PushNotificationService(context, prefs)
        val notifications = NotificationRepository(db.notificationDao(), push)
        tasks = TaskRepository(context, db, db.taskDao(), db.userDao(), db.notificationDao(), db.taskReactionDao(), push)
        schedules = RecurringScheduleRepository(context, db, notifications)
        val families = FamilyRepository(db, db.familyDao(), db.userDao(), RewardRepository(context, db, db.rewardDao(), notifications))
        compose.activityRule.scenario.onActivity { activity ->
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                    HomeViewModel::class.java -> HomeViewModel(
                        tasks,
                        UserRepository(db.userDao()), families, ProofImageStorage(context), schedules, prefs, SavedStateHandle()
                    ) as T
                    else -> RecurringScheduleViewModel(schedules) as T
                }
            }
            val provider = ViewModelProvider(activity, factory)
            home = provider[HomeViewModel::class.java]
            recurring = provider[RecurringScheduleViewModel::class.java]
            home.setCurrentUser(mom)
            activity.setContent {
                val user by home.currentUser.collectAsState()
                key(entry.intValue) {
                    session = rememberUnifiedRecurringSaveSession(
                        active = mode.value == TaskCreationMode.RECURRING, actor = user,
                        viewModel = recurring, store = home.recurringDraftStore,
                        onRestore = { restoreCount++; mode.value = TaskCreationMode.RECURRING },
                        onSaved = {}, onClose = {}
                    )
                }
            }
        }
        waitFor { session.formReady }
    }

    @After fun cleanup() {
        compose.activityRule.scenario.onActivity { it.viewModelStore.clear() }
        db.close()
    }

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        compose.waitForIdle()
    }

    @Test fun actualCreationControlsCanSaveAnAutomaticallyRepeatingFlexibleGoal() = runBlocking<Unit> {
        val monday = java.time.LocalDate.of(2099, 6, 1)
            .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        schedules.clock = java.time.Clock.fixed(monday.atTime(12, 0).toInstant(java.time.ZoneOffset.UTC), java.time.ZoneOffset.UTC)
        var saved = false
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CreateEditTaskScreen(home, onBack = { saved = true },
                    initialCreationMode = TaskCreationMode.FLEXIBLE_WEEKLY.name, recurringViewModel = recurring)
            }
        }
        waitFor { home.familyMembers.value.any { it.id == na.id } }
        compose.onNodeWithText(compose.activity.getString(R.string.task_title_hint))
            .performScrollTo().performTextInput("Read weekly")
        // Click the labelled recipient row; a generic sibling matcher also matches the repeat checkbox.
        compose.onNodeWithText("Na", substring = true).performScrollTo().performClick()
        compose.onNode(isToggleable() and hasAnyAncestor(hasText("Na", substring = true))).assertIsOn()
        compose.onNode(isToggleable() and hasAnySibling(
            hasText(compose.activity.getString(R.string.tk_flexible_repeat_weekly))))
            .performScrollTo().performClick().assertIsOn()
        waitFor {
            runCatching {
                compose.onNodeWithText(compose.activity.getString(R.string.tk_btn_create_recurring)).assertIsEnabled()
                true
            }.getOrDefault(false)
        }
        compose.onNodeWithText(compose.activity.getString(R.string.tk_flexible_daily_hint))
            .performScrollTo().assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.tk_btn_create_recurring))
            .performScrollTo().assertIsEnabled().performClick()
        waitFor { saved }
        val schedule = db.recurringScheduleDao().getByFamilyOnce("f").single()
        assertTrue(schedule.isFlexibleWeekly)
        assertEquals(3, schedule.targetCount)
        assertEquals(na.id, schedule.assignedToUserId)
        val goal = db.taskDao().getTasksByFamily("f").first().single()
        assertTrue(goal.isFlexibleWeekly)
        assertEquals(3, goal.targetCount)
        assertEquals(na.id, goal.assignedToUserId)
    }

    @Test fun detailAllowsTodaysProofWhileYesterdayIsStillPending() = runBlocking<Unit> {
        val zone = java.time.ZoneId.systemDefault()
        val instant = java.time.Instant.now()
        val yesterday = instant.atZone(zone).toLocalDate().minusDays(1).atTime(12, 0).atZone(zone).toInstant()
        tasks.clock = java.time.Clock.fixed(yesterday, zone)
        assertEquals(TaskActionResult.SUCCESS, tasks.createTask(Task("daily-queue", "Daily queue",
            familyId = "f", assignedToUserId = na.id, createdByUserId = mom.id,
            taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 3,
            deadlineTimestamp = instant.plusSeconds(7 * 86_400).toEpochMilli()), mom))
        assertEquals(TaskActionResult.SUCCESS, tasks.submitTaskProof("daily-queue", "yesterday.jpg", "Yesterday", na))
        tasks.clock = java.time.Clock.fixed(instant, zone)
        compose.runOnIdle { home.setCurrentUser(na) }
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { TaskDetailScreen("daily-queue", home, onBack = {}) }
        }
        waitFor { home.currentUser.value?.id == na.id && home.familyTasks.value.any { it.id == "daily-queue" } }
        compose.onNodeWithText(compose.activity.getString(R.string.btn_pick_images))
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText(compose.activity.getString(R.string.proof_section_title))
            .performScrollTo().assertIsDisplayed()
        assertEquals(TaskStatus.PENDING_APPROVAL, db.taskDao().getTaskById("daily-queue")!!.status)
        assertEquals(1, db.taskSubmissionDao().getForTask("daily-queue").size)
    }

    @Test fun reselectingFlexibleModeKeepsSevenRoundDeadlineOnWednesday() = runBlocking<Unit> {
        val oldZone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            val wednesday = java.time.LocalDate.of(2099, 6, 1)
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.WEDNESDAY))
            val instant = wednesday.atTime(12, 0).toInstant(java.time.ZoneOffset.UTC)
            val now = instant.toEpochMilli()
            tasks.clock = java.time.Clock.fixed(instant, java.time.ZoneOffset.UTC)
            var saved = false
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    CreateEditTaskScreen(home, onBack = { saved = true },
                        initialCreationMode = TaskCreationMode.FLEXIBLE_WEEKLY.name,
                        recurringViewModel = recurring, currentTimeMillis = { now })
                }
            }
            waitFor { home.familyMembers.value.any { it.id == na.id } }
            compose.onNodeWithText(compose.activity.getString(R.string.task_title_hint))
                .performScrollTo().performTextInput("Seven rounds")
            compose.onNodeWithText("Na", substring = true).performScrollTo().performClick()
            compose.onNodeWithText("7").performScrollTo().performClick().assertIsSelected()
            // A redundant click must not reset the seven-date default to this Sunday.
            compose.onNodeWithText(compose.activity.getString(R.string.tk_type_flexible_weekly))
                .performScrollTo().assertIsSelected().performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.btn_create_and_assign))
                .performScrollTo().assertIsEnabled().performClick()
            waitFor { saved }
            val created = db.taskDao().getTasksByFamily("f").first().single()
            assertEquals(7, created.targetCount)
            assertEquals(defaultFlexibleWeeklyDeadlineMillis(now, minimumWorkDays = 7), created.deadlineTimestamp)
            assertEquals(wednesday.plusDays(11), java.time.Instant.ofEpochMilli(created.deadlineTimestamp)
                .atZone(java.time.ZoneOffset.UTC).toLocalDate())
        } finally {
            java.util.TimeZone.setDefault(oldZone)
        }
    }

    @Test fun enteringNominalGapTimeDoesNotRewriteFollowingWeeks() = runBlocking<Unit> {
        checkNominalGapTime(restoreDraft = false)
    }

    @Test fun recoveringNominalGapTimeDoesNotResolveItThroughATimestamp() = runBlocking<Unit> {
        checkNominalGapTime(restoreDraft = true)
    }

    private suspend fun checkNominalGapTime(restoreDraft: Boolean) {
        val oldZone = java.util.TimeZone.getDefault()
        try {
            val zone = java.time.ZoneId.of("America/New_York")
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone))
            val fakeNow = java.time.LocalDate.of(2026, 3, 6).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            schedules.clock = java.time.Clock.fixed(java.time.Instant.ofEpochMilli(fakeNow), zone)
            if (restoreDraft) compose.runOnIdle {
                home.recurringDraftStore.put(mom.id, mom.familyId, UnifiedRecurringDraft(
                    "gap-request", null, "Recovered time", "", "10", TaskPriority.MEDIUM,
                    listOf(na.id), RecurringAssignmentMode.SHARED, RepeatType.WEEKLY, 1, 150,
                    TaskMode.FLEXIBLE_WEEKLY, 3))
            }
            var saved = false
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    CreateEditTaskScreen(home, onBack = { saved = true },
                        initialCreationMode = if (restoreDraft) TaskCreationMode.ONE_TIME.name else TaskCreationMode.FLEXIBLE_WEEKLY.name,
                        recurringViewModel = recurring, currentTimeMillis = { fakeNow })
                }
            }
            waitFor { home.familyMembers.value.any { it.id == na.id } }
            if (!restoreDraft) {
                compose.onNodeWithText(compose.activity.getString(R.string.task_title_hint))
                    .performScrollTo().performTextInput("Nominal time")
                compose.onNodeWithText("Na", substring = true).performScrollTo().performClick()
                compose.onNode(isToggleable() and hasAnySibling(
                    hasText(compose.activity.getString(R.string.tk_flexible_repeat_weekly))))
                    .performScrollTo().performClick()
                compose.onNodeWithText("20:00").performScrollTo().performClick()
                compose.runOnIdle {
                    val picker = org.robolectric.shadows.ShadowDialog.getLatestDialog() as android.app.TimePickerDialog
                    picker.updateTime(2, 30)
                    picker.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
                }
            }
            waitFor {
                runCatching {
                    compose.onNodeWithText("02:30").assertExists()
                    compose.onNodeWithText(compose.activity.getString(R.string.tk_btn_create_recurring)).assertIsEnabled()
                    true
                }.getOrDefault(false)
            }
            compose.onNodeWithText(compose.activity.getString(R.string.tk_btn_create_recurring))
                .performScrollTo().performClick()
            waitFor { saved }
            val stored = db.recurringScheduleDao().getByFamilyOnce("f").single()
            assertEquals(150, stored.dueMinuteOfDay)
            val transition = java.time.Instant.ofEpochMilli(stored.dueAtMillis(java.time.LocalDate.of(2026, 3, 2), zone)).atZone(zone)
            val nextWeek = java.time.Instant.ofEpochMilli(stored.dueAtMillis(java.time.LocalDate.of(2026, 3, 9), zone)).atZone(zone)
            assertEquals(3, transition.hour)
            assertEquals(30, transition.minute)
            assertEquals(2, nextWeek.hour)
            assertEquals(30, nextWeek.minute)
        } finally {
            java.util.TimeZone.setDefault(oldZone)
        }
    }

    private fun saveOther(type: TaskCreationMode, requestId: String) {
        compose.runOnIdle {
            mode.value = type
            home.createTask(
                title = "Different task", description = "", assignedToUser = na,
                priority = TaskPriority.MEDIUM, points = 10,
                deadlineTimestamp = System.currentTimeMillis() + (if (type == TaskCreationMode.FLEXIBLE_WEEKLY) 3 else 1) * 86_400_000L,
                taskMode = if (type == TaskCreationMode.FLEXIBLE_WEEKLY) TaskMode.FLEXIBLE_WEEKLY else TaskMode.FIXED,
                targetCount = if (type == TaskCreationMode.FLEXIBLE_WEEKLY) 3 else 1,
                abandonedRecurringRequestId = requestId,
                onResult = { ordinaryResult = it }
            )
        }
        waitFor { ordinaryResult != null }
        assertEquals(TaskActionResult.SUCCESS, ordinaryResult)
    }

    private fun failedRecurringThenOther(type: TaskCreationMode) {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_schedule BEFORE INSERT ON recurring_creation_requests BEGIN SELECT RAISE(ABORT, 'test failure'); END"
        )
        val requestId = session.requestId
        compose.runOnIdle { session.save(draft, input) }
        waitFor { session.result == RecurringResult.PERSISTENCE_ERROR && session.formReady }
        assertNotNull(home.recurringDraftStore.get(mom.id, "f"))
        saveOther(type, requestId)
        assertNull(home.recurringDraftStore.get(mom.id, "f"))
        val previousRestores = restoreCount
        compose.runOnIdle { entry.intValue++; mode.value = TaskCreationMode.ONE_TIME }
        waitFor { session.initialized }
        assertEquals(TaskCreationMode.ONE_TIME, mode.value)
        assertEquals(previousRestores, restoreCount)
        runBlocking {
            assertTrue(db.recurringScheduleDao().getByFamilyOnce("f").isEmpty())
            assertEquals(1, db.taskDao().getTasksByFamily("f").first().size)
        }
    }

    @Test fun failureThenOneTimeSave_doesNotRestoreAbandonedRecurringDraft() = failedRecurringThenOther(TaskCreationMode.ONE_TIME)
    @Test fun failureThenFlexibleSave_doesNotRestoreAbandonedRecurringDraft() = failedRecurringThenOther(TaskCreationMode.FLEXIBLE_WEEKLY)

    @Test fun uncertainCommit_keepsRecoveryIdentityDespiteOtherTaskSuccess() {
        val requestId = session.requestId
        home.recurringDraftStore.put(mom.id, "f", draft.copy(requestId = requestId))
        db.openHelper.writableDatabase.execSQL("DROP TABLE recurring_creation_requests")
        saveOther(TaskCreationMode.ONE_TIME, requestId)
        assertEquals(requestId, home.recurringDraftStore.get(mom.id, "f")!!.requestId)
    }

    @Test fun committedRequest_cannotBeDiscardedAsUncommitted() = runBlocking<Unit> {
        val requestId = session.requestId
        home.recurringDraftStore.put(mom.id, "f", draft.copy(requestId = requestId))
        assertEquals(RecurringResult.SAVED, schedules.saveSchedule(mom, null, input, requestId))
        saveOther(TaskCreationMode.ONE_TIME, requestId)
        assertEquals(requestId, home.recurringDraftStore.get(mom.id, "f")!!.requestId)
        assertEquals(1, db.recurringScheduleDao().getByFamilyOnce("f").size)
    }
    private fun assertLookupFailureAllowsActualTaskTypeChoice(type: TaskCreationMode) {
        val requestId = session.requestId
        home.recurringDraftStore.put(mom.id, "f", draft.copy(requestId = requestId))
        db.openHelper.writableDatabase.execSQL("DROP TABLE recurring_creation_requests")
        compose.runOnIdle { recurring.resolveEditor(mom, requestId, retry = true) }
        waitFor { recurring.editorLookup.value?.failed == true }
        var returned = false
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CreateEditTaskScreen(
                    viewModel = home, onBack = { returned = true },
                    initialCreationMode = TaskCreationMode.RECURRING.name, recurringViewModel = recurring
                )
            }
        }
        val storageError = compose.activity.getString(R.string.rec_err_storage)
        waitFor { compose.onAllNodesWithText(storageError).fetchSemanticsNodes().isNotEmpty() }
        val label = compose.activity.getString(
            if (type == TaskCreationMode.ONE_TIME) R.string.tk_type_one_time else R.string.tk_type_flexible_weekly
        )
        compose.onNodeWithText(label).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(label).assertIsSelected()
        val saveLabel = compose.activity.getString(R.string.btn_create_and_assign)
        compose.onNodeWithText(saveLabel).performScrollTo()
        waitFor { compose.onAllNodes(hasText(saveLabel) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(saveLabel).assertIsEnabled().performClick()
        waitFor { returned }
        assertEquals(requestId, home.recurringDraftStore.get(mom.id, "f")!!.requestId)
        runBlocking {
            val saved = db.taskDao().getTasksByFamily("f").first().single()
            assertEquals(if (type == TaskCreationMode.ONE_TIME) TaskMode.FIXED else TaskMode.FLEXIBLE_WEEKLY, saved.taskMode)
        }
    }

    @Test fun actualScreenLookupFailure_allowsOneTimeCreationAndRetainsUnknownRequest() =
        assertLookupFailureAllowsActualTaskTypeChoice(TaskCreationMode.ONE_TIME)

    @Test fun actualScreenLookupFailure_allowsFlexibleCreationAndRetainsUnknownRequest() =
        assertLookupFailureAllowsActualTaskTypeChoice(TaskCreationMode.FLEXIBLE_WEEKLY)

    @Test fun actualScreenRecoveredEdit_stillDisablesTypeSwitching() = runBlocking<Unit> {
        val requestId = session.requestId
        home.recurringDraftStore.put(mom.id, "f", draft.copy(requestId = requestId))
        schedules.saveSchedule(mom, null, input, requestId)
        compose.runOnIdle { recurring.resolveEditor(mom, requestId, retry = true) }
        waitFor { recurring.editorLookup.value?.lookup?.status == CreationRequestStatus.COMMITTED }
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CreateEditTaskScreen(home, onBack = {}, initialCreationMode = TaskCreationMode.RECURRING.name,
                    recurringViewModel = recurring)
            }
        }
        compose.onNodeWithText(compose.activity.getString(R.string.rec_continue_edit)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.tk_type_one_time)).assertIsNotEnabled()
        compose.onNodeWithText(compose.activity.getString(R.string.tk_type_flexible_weekly)).assertIsNotEnabled()
    }
}
