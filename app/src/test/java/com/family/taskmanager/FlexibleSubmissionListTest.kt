package com.family.taskmanager

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.family.taskmanager.data.model.*
import com.family.taskmanager.ui.task.FlexibleSubmissionList
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "en-rUS-w320dp-h891dp")
@LooperMode(LooperMode.Mode.PAUSED)
class FlexibleSubmissionListTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val task = Task("goal", "Read", familyId = "f", assignedToUserId = "na",
        createdByUserId = "mom", taskMode = TaskMode.FLEXIBLE_WEEKLY, targetCount = 7,
        status = TaskStatus.PENDING_APPROVAL, pendingSubmissionCount = 3)
    private val monday = LocalDate.of(2026, 11, 23).toEpochDay()
    private fun submission(revision: Int) = TaskSubmission("goal", revision, "f", "na", "Na", 0,
        monday + revision - 1, "proof-$revision.jpg", "Day $revision proof", 10, revision.toLong())
    private val rows = mutableStateOf(listOf(submission(1), submission(2), submission(3)))
    private var approved: Task? = null
    private var rejected: Task? = null

    private fun show(canReview: Boolean) {
        compose.activity.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FlexibleSubmissionList(task, rows.value, canReview,
                        onApprove = { approved = it }, onReject = { rejected = it },
                        onViewPhotos = { _, _ -> })
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun parentsReviewTheChosenDate_notTheTaskHeadOrNewestSubmission() {
        show(canReview = true)
        compose.onNodeWithText("Day 2 proof").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("approve-2").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(2, approved!!.submissionRevision)
            assertEquals("proof-2.jpg", approved!!.proofImageUrl)
            assertEquals(monday + 1, approved!!.proofSubmittedEpochDay)
            rows.value = rows.value.map { if (it.revision == 2) it.copy(status = SubmissionStatus.APPROVED) else it }
        }
        compose.onNodeWithTag("approve-2").assertDoesNotExist()
        compose.onNodeWithTag("reject-1").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, rejected!!.submissionRevision)
            assertEquals("proof-1.jpg", rejected!!.proofImageUrl)
            assertEquals(monday, rejected!!.proofSubmittedEpochDay)
        }
        compose.onNodeWithTag("approve-3").performScrollTo().assertIsDisplayed()
    }

    @Test fun workerCanSeeEachProofWithoutReviewControls() {
        show(canReview = false)
        (1..3).forEach { revision ->
            compose.onNodeWithText("Day $revision proof").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("approve-$revision").assertDoesNotExist()
            compose.onNodeWithTag("reject-$revision").assertDoesNotExist()
        }
    }
}
