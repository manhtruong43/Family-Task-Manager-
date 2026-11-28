package com.family.taskmanager.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

enum class SubmissionStatus { PENDING, APPROVED, REJECTED, CANCELLED }

/** Một lượt làm độc lập; ngày nộp và minh chứng không bị lượt của ngày sau ghi đè. */
@Entity(
    tableName = "task_submissions",
    primaryKeys = ["taskId", "revision"],
    foreignKeys = [ForeignKey(entity = Task::class, parentColumns = ["id"],
        childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("familyId")]
)
data class TaskSubmission(
    val taskId: String,
    val revision: Int,
    val familyId: String,
    val userId: String,
    val workerName: String,
    val generation: Long,
    val workEpochDay: Long,
    val proofImageUrl: String,
    val proofNote: String,
    val points: Int,
    val submittedAt: Long,
    val status: SubmissionStatus = SubmissionStatus.PENDING,
    val reviewedAt: Long = 0L,
    val reviewedBy: String = ""
) {
    /** Bản chụp đúng lượt đang xem, dùng hợp đồng duyệt hiện có. */
    fun asReviewTask(task: Task): Task = task.copy(
        assignedToUserId = userId, assignedToUserName = workerName,
        submissionRevision = revision, proofImageUrl = proofImageUrl,
        proofNote = proofNote, proofSubmittedEpochDay = workEpochDay, points = points
    )
}
