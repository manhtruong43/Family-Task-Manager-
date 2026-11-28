package com.family.taskmanager.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.family.taskmanager.data.model.TaskSubmission
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskSubmissionDao {
    @Insert
    suspend fun insert(submission: TaskSubmission)

    @Query("SELECT s.* FROM task_submissions s JOIN tasks t ON t.id = s.taskId WHERE s.taskId = :taskId AND t.familyId = :familyId ORDER BY s.revision")
    fun observe(taskId: String, familyId: String): Flow<List<TaskSubmission>>

    @Query("SELECT * FROM task_submissions WHERE taskId = :taskId ORDER BY revision")
    suspend fun getForTask(taskId: String): List<TaskSubmission>

    @Query("SELECT * FROM task_submissions WHERE taskId = :taskId AND revision = :revision")
    suspend fun get(taskId: String, revision: Int): TaskSubmission?

    @Query("SELECT COALESCE(MAX(revision), 0) FROM task_submissions WHERE taskId = :taskId")
    suspend fun maxRevision(taskId: String): Int

    @Query("SELECT * FROM task_submissions WHERE taskId = :taskId AND generation = :generation AND userId = :userId AND status = 'PENDING' ORDER BY revision")
    suspend fun pending(taskId: String, generation: Long, userId: String): List<TaskSubmission>

    @Query("UPDATE task_submissions SET status = :status, reviewedAt = :reviewedAt, reviewedBy = :reviewerId WHERE taskId = :taskId AND revision = :revision AND status = 'PENDING'")
    suspend fun review(taskId: String, revision: Int, status: String, reviewedAt: Long, reviewerId: String): Int

    @Query("UPDATE task_submissions SET status = 'CANCELLED' WHERE status = 'PENDING' AND userId = :userId AND taskId IN (SELECT id FROM tasks WHERE familyId = :familyId AND assignedToUserId = :userId AND status != 'COMPLETED')")
    suspend fun cancelForDepartingMember(familyId: String, userId: String)
}
