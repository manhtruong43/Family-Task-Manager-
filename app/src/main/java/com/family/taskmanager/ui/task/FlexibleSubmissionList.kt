package com.family.taskmanager.ui.task

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.rememberAsyncImagePainter
import com.family.taskmanager.R
import com.family.taskmanager.data.model.SubmissionStatus
import com.family.taskmanager.data.model.Task
import com.family.taskmanager.data.model.TaskSubmission
import com.family.taskmanager.ui.theme.GlassCard
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Hiện đúng ảnh/ngày của từng lượt, không đổi mục tiêu duyệt khi lượt mới được nộp. */
@Composable
internal fun FlexibleSubmissionList(
    task: Task,
    submissions: List<TaskSubmission>,
    canReview: Boolean,
    onApprove: (Task) -> Unit,
    onReject: (Task) -> Unit,
    onViewPhotos: (List<String>, Int) -> Unit
) {
    val locale = LocalConfiguration.current.locales[0]
    submissions.forEach { submission ->
        key(submission.taskId, submission.revision) {
            GlassCard(modifier = Modifier.fillMaxWidth().testTag("submission-${submission.revision}")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val date = if (submission.workEpochDay < 0) stringResource(R.string.tk_submission_unknown_date)
                        else LocalDate.ofEpochDay(submission.workEpochDay)
                            .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
                    Text(stringResource(R.string.tk_submission_date, date, submission.workerName), color = Color.White)
                    val statusLabel = when (submission.status) {
                        SubmissionStatus.PENDING -> R.string.task_status_pending
                        SubmissionStatus.APPROVED -> R.string.task_status_completed
                        SubmissionStatus.REJECTED -> R.string.task_status_rejected
                        SubmissionStatus.CANCELLED -> R.string.tk_submission_cancelled
                    }
                    Text(stringResource(statusLabel), color = Color.White)
                    val images = submission.proofImageUrl.split(",").map(String::trim).filter(String::isNotEmpty)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(images) { index, path ->
                            Image(painter = rememberAsyncImagePainter(path),
                                contentDescription = stringResource(R.string.cd_proof_image, index + 1),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(110.dp).clickable { onViewPhotos(images, index) })
                        }
                    }
                    if (submission.proofNote.isNotBlank()) Text(submission.proofNote, color = Color.White)
                    if (canReview && submission.status == SubmissionStatus.PENDING &&
                        submission.userId == task.assignedToUserId && submission.generation == task.reminderGeneration) {
                        val snapshot = submission.asReviewTask(task)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onApprove(snapshot) },
                                modifier = Modifier.weight(1f).testTag("approve-${submission.revision}")) {
                                Text(stringResource(R.string.btn_approve_award))
                            }
                            OutlinedButton(onClick = { onReject(snapshot) },
                                modifier = Modifier.weight(1f).testTag("reject-${submission.revision}")) {
                                Text(stringResource(R.string.btn_reject))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
