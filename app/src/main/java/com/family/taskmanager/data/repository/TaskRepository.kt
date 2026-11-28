package com.family.taskmanager.data.repository

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.family.taskmanager.R
import com.family.taskmanager.data.local.AppDatabase
import com.family.taskmanager.data.local.NotificationDao
import com.family.taskmanager.data.local.TaskDao
import com.family.taskmanager.data.local.TaskReactionDao
import com.family.taskmanager.data.local.UserDao
import com.family.taskmanager.data.model.NotificationItem
import com.family.taskmanager.data.model.Task
import com.family.taskmanager.data.model.TaskApproval
import com.family.taskmanager.data.model.TaskSubmission
import com.family.taskmanager.data.model.SubmissionStatus
import com.family.taskmanager.data.model.FlexibleWorkDates
import com.family.taskmanager.data.model.TaskMode
import com.family.taskmanager.data.model.TaskPriority
import com.family.taskmanager.data.model.TaskReaction
import com.family.taskmanager.data.model.TaskStatus
import com.family.taskmanager.data.model.User
import com.family.taskmanager.data.model.UserRole
import com.family.taskmanager.data.service.PushNotificationService
import com.family.taskmanager.data.service.ServiceLocale
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Nghiệp vụ nhiệm vụ: tạo, bắt đầu, nộp minh chứng, duyệt, từ chối.
 *
 * Mọi thao tác thay đổi dữ liệu đều nhận [User] đang thao tác (actor) và kiểm tra quyền
 * bằng [TaskPermissions] trên dữ liệu MỚI NHẤT trong DB - không tin việc giao diện đã ẩn nút.
 */
@Singleton
class TaskRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val taskDao: TaskDao,
    private val userDao: UserDao,
    private val notificationDao: NotificationDao,
    private val taskReactionDao: TaskReactionDao,
    private val pushNotificationService: PushNotificationService
) {
    companion object {
        private const val TAG = "TaskRepository"
        const val MAX_TASK_POINTS = 100_000
        private val SUBMITTABLE_STATUSES = setOf(TaskStatus.TODO, TaskStatus.IN_PROGRESS, TaskStatus.REJECTED)
    }

    private val proofImageStorage = ProofImageStorage(context)
    private var clockOverride: java.time.Clock? = null
    /** Mặc định lấy lại múi giờ máy mỗi lần; clock được gán trong test giữ nguyên zone của test. */
    internal var clock: java.time.Clock
        get() = clockOverride ?: java.time.Clock.systemDefaultZone()
        set(value) { clockOverride = value }
    private fun workDay(): Long = java.time.LocalDate.now(clock).toEpochDay()

    /** Cho phép bài kiểm thử giả lập việc gửi push hệ thống và quan sát log lỗi sau commit. */
    internal var systemPushSender: (title: String, message: String) -> Unit = { title, message ->
        pushNotificationService.sendTaskNotification(title, message)
    }
    internal var onExpectedPushFailure: (title: String, error: Throwable) -> Unit = { title, error ->
        Log.w(TAG, "Inbox saved; system task notification unavailable (title=$title)", error)
    }
    internal var onUnexpectedPushFailure: (title: String, error: Throwable) -> Unit = { title, error ->
        Log.e(TAG, "Inbox saved; unexpected error sending system task notification after commit (title=$title)", error)
    }

    fun getTasksByFamily(familyId: String): Flow<List<Task>> =
        taskDao.getTasksByFamily(familyId)

    fun getApprovalsByFamily(familyId: String): Flow<List<TaskApproval>> =
        database.taskApprovalDao().observeByFamily(familyId)

    fun getSubmissionsByTask(taskId: String, familyId: String): Flow<List<TaskSubmission>> =
        database.taskSubmissionDao().observe(taskId, familyId)

    fun getTasksByUser(userId: String): Flow<List<Task>> =
        taskDao.getTasksByUser(userId)

    suspend fun getTaskById(taskId: String): Task? =
        taskDao.getTaskById(taskId)

    fun getReactionsByTask(taskId: String): Flow<List<TaskReaction>> =
        taskReactionDao.getReactionsByTask(taskId)

    suspend fun toggleReaction(taskId: String, user: User, emoji: String) {
        database.withTransaction {
            val freshUser = userDao.getUserByIdSync(user.id) ?: return@withTransaction
            val task = taskDao.getTaskById(taskId) ?: return@withTransaction
            if (!TaskPermissions.sameFamily(freshUser, task)) return@withTransaction

            val existing = taskReactionDao.getUserReaction(taskId, freshUser.id, emoji)
            if (existing != null) {
                taskReactionDao.deleteReaction(taskId, freshUser.id, emoji)
            } else {
                val reaction = TaskReaction(
                    id = UUID.randomUUID().toString(),
                    taskId = taskId,
                    userId = freshUser.id,
                    userName = freshUser.name,
                    emoji = emoji
                )
                taskReactionDao.insertReaction(reaction)
            }
        }
    }

    private data class PendingPush(
        val title: String,
        val message: String
    )

    // ─────────────────────────── Tạo nhiệm vụ (Admin) ───────────────────────────

    suspend fun createTask(task: Task, actor: User): TaskActionResult {
        val res = ServiceLocale.localizedContext(context)
        var result = TaskActionResult.SUCCESS
        var pendingPush: PendingPush? = null
        val inserted = database.withTransaction<Task?> {
            val freshActor = userDao.getUserByIdSync(actor.id)
            if (!TaskPermissions.canCreate(freshActor) || task.familyId != freshActor!!.familyId) {
                result = TaskActionResult.NOT_ALLOWED
                return@withTransaction null
            }
            val actionClock = clock
            val now = actionClock.millis()
            if (task.title.isBlank() || task.points !in 0..MAX_TASK_POINTS ||
                (task.deadlineTimestamp != 0L && task.deadlineTimestamp <= now) ||
                !isValidTaskModeConfig(task.taskMode, task.targetCount, task.reminderLeadMinutes)
            ) {
                result = TaskActionResult.INVALID_INPUT
                return@withTransaction null
            }
            // ID đã dùng không được ghi đè hoặc tái sử dụng: lịch sử duyệt gắn với ID này.
            if (taskDao.getTaskById(task.id) != null || database.taskApprovalDao().hasTaskHistory(task.id)) {
                result = TaskActionResult.INVALID_INPUT
                return@withTransaction null
            }
            // Mỗi mục tiêu linh hoạt thuộc riêng một người, không dùng chung bộ đếm.
            if (task.taskMode == TaskMode.FLEXIBLE_WEEKLY && task.assignedToUserId.isBlank()) {
                result = TaskActionResult.INVALID_INPUT
                return@withTransaction null
            }
            // Giao đích danh: người nhận phải cùng nhà, không phải chính người giao, và phải có người duyệt hợp lệ
            val admins = userDao.getUsersByRoleSync(freshActor.familyId, UserRole.ADMIN)
            val assignee = if (task.assignedToUserId.isNotEmpty()) {
                val found = userDao.getUserByIdSync(task.assignedToUserId)
                val hasReviewer = found != null && (found.role != UserRole.ADMIN || admins.any { it.id != found.id })
                if (!TaskPermissions.canAssignTo(freshActor, found, hasReviewer)) {
                    result = TaskActionResult.INVALID_INPUT
                    return@withTransaction null
                }
                found
            } else {
                null
            }

            if (task.isFlexibleWeekly && task.deadlineTimestamp != 0L &&
                FlexibleWorkDates.countAvailable(now, task.deadlineTimestamp, actionClock.zone) < task.targetCount) {
                result = TaskActionResult.INSUFFICIENT_WORK_DAYS
                return@withTransaction null
            }

            // Không giao đích danh = việc chung "ai làm cũng được"
            // Luôn lấy createdByUserId và assignedToUserName từ DB để đảm bảo chính xác
            val toInsert = task.copy(
                title = task.title.trim(),
                description = task.description.trim(),
                familyId = freshActor.familyId,
                createdByUserId = freshActor.id,
                assignedToUserId = assignee?.id.orEmpty(),
                assignedToUserName = assignee?.name.orEmpty(),
                openToAll = assignee == null,
                completedCount = 0,
                pendingSubmissionCount = 0,
                reminderGeneration = 0L,
                targetCount = if (task.taskMode == TaskMode.FLEXIBLE_WEEKLY) task.targetCount else 1
            )
            taskDao.insertTask(toInsert)
            pendingPush = insertNewTaskNotificationsInTx(toInsert, res)
            toInsert
        } ?: return result

        sendSystemPushSafely(pendingPush)
        return TaskActionResult.SUCCESS
    }

    /**
     * "Mỗi người đều làm": tạo cho mỗi người trong [assigneeIds] một nhiệm vụ riêng từ [template]
     * (cùng tên, mô tả, điểm, hạn). Kiểm tra tất cả và lưu tất cả trong CÙNG 1 transaction:
     * hoặc tạo đủ cho mọi người, hoặc không tạo việc nào.
     */
    suspend fun createTaskForEach(template: Task, assigneeIds: List<String>, actor: User): TaskActionResult {
        val ids = assigneeIds.filter { it.isNotBlank() }.distinct()
        val res = ServiceLocale.localizedContext(context)
        var result = TaskActionResult.SUCCESS
        val pendingPushes = mutableListOf<PendingPush>()
        val createdTasks = database.withTransaction<List<Task>?> {
            val freshActor = userDao.getUserByIdSync(actor.id)
            if (!TaskPermissions.canCreate(freshActor) || template.familyId != freshActor!!.familyId) {
                result = TaskActionResult.NOT_ALLOWED
                return@withTransaction null
            }
            val actionClock = clock
            val now = actionClock.millis()
            if (template.title.isBlank() || template.points !in 0..MAX_TASK_POINTS || ids.isEmpty() ||
                (template.deadlineTimestamp != 0L && template.deadlineTimestamp <= now) ||
                !isValidTaskModeConfig(template.taskMode, template.targetCount, template.reminderLeadMinutes)
            ) {
                result = TaskActionResult.INVALID_INPUT
                return@withTransaction null
            }
            val admins = userDao.getUsersByRoleSync(freshActor.familyId, UserRole.ADMIN)
            val assignees = ids.map { userDao.getUserByIdSync(it) }
            if (assignees.any { assignee ->
                    val hasReviewer = assignee != null &&
                        (assignee.role != UserRole.ADMIN || admins.any { it.id != assignee.id })
                    !TaskPermissions.canAssignTo(freshActor, assignee, hasReviewer)
                }
            ) {
                result = TaskActionResult.INVALID_INPUT
                return@withTransaction null
            }

            if (template.isFlexibleWeekly && template.deadlineTimestamp != 0L &&
                FlexibleWorkDates.countAvailable(now, template.deadlineTimestamp, actionClock.zone) < template.targetCount) {
                result = TaskActionResult.INSUFFICIENT_WORK_DAYS
                return@withTransaction null
            }
            val tasks = assignees.filterNotNull().map { assignee ->
                template.copy(
                    id = UUID.randomUUID().toString(),
                    title = template.title.trim(),
                    description = template.description.trim(),
                    familyId = freshActor.familyId,
                    assignedToUserId = assignee.id,
                    assignedToUserName = assignee.name,
                    createdByUserId = freshActor.id,
                    status = TaskStatus.TODO,
                    openToAll = false,
                    completedCount = 0,
                    pendingSubmissionCount = 0,
                    reminderGeneration = 0L,
                    proofImageUrl = "",
                    proofNote = "",
                    submissionRevision = 0,
                    targetCount = if (template.taskMode == TaskMode.FLEXIBLE_WEEKLY) template.targetCount else 1
                )
            }
            tasks.forEach { taskItem ->
                taskDao.insertTask(taskItem)
                insertNewTaskNotificationsInTx(taskItem, res)?.let { pendingPushes.add(it) }
            }
            tasks
        } ?: return result

        pendingPushes.forEach { sendSystemPushSafely(it) }
        return TaskActionResult.SUCCESS
    }

    // ─────────────────────────── Người được giao ───────────────────────────

    /**
     * Chuyển nhiệm vụ sang "Đang làm". Chỉ người được giao (hoặc thành viên hợp lệ với việc chung),
     * và chỉ từ TODO / REJECTED.
     * Với việc chung (assignedToUserId đang rỗng), người bấm "Bắt đầu làm" nhận việc ngay trong transaction
     * để không xảy ra cảnh nhiều người cùng làm rồi chỉ người nộp trước được tính.
     */
    suspend fun startTask(taskId: String, actor: User): TaskActionResult =
        database.withTransaction {
            val task = taskDao.getTaskById(taskId) ?: return@withTransaction TaskActionResult.NOT_FOUND
            val freshActor = userDao.getUserByIdSync(actor.id) ?: return@withTransaction TaskActionResult.NOT_ALLOWED
            val hasReviewer = freshActor.role != UserRole.ADMIN ||
                hasOtherAdminInFamily(task.familyId, freshActor.id)
            if (!TaskPermissions.canWork(freshActor, task, hasReviewer)) {
                return@withTransaction TaskActionResult.NOT_ALLOWED
            }
            if (task.status != TaskStatus.TODO && task.status != TaskStatus.REJECTED) {
                return@withTransaction TaskActionResult.INVALID_STATE
            }
            if (task.assignedToUserId.isEmpty()) {
                val claimed = task.copy(
                    status = TaskStatus.IN_PROGRESS,
                    assignedToUserId = freshActor.id,
                    assignedToUserName = freshActor.name,
                    reminderGeneration = task.reminderGeneration + 1,
                    openToAll = task.taskMode != TaskMode.FLEXIBLE_WEEKLY
                )
                taskDao.updateTask(claimed)
                TaskActionResult.SUCCESS
            } else {
                taskDao.updateTask(task.copy(
                    status = TaskStatus.IN_PROGRESS,
                    openToAll = task.taskMode != TaskMode.FLEXIBLE_WEEKLY && task.openToAll
                ))
                TaskActionResult.SUCCESS
            }
        }

    /**
     * Đặt lại về "Chưa làm" - chỉ người được giao, chỉ khi đang IN_PROGRESS (trong cùng 1 transaction).
     * Nếu đây là việc chung (openToAll = true) vừa được nhận thì trả lại cho cả nhà.
     */
    suspend fun resetTaskToTodo(taskId: String, actor: User): TaskActionResult =
        database.withTransaction {
            val task = taskDao.getTaskById(taskId) ?: return@withTransaction TaskActionResult.NOT_FOUND
            val freshActor = userDao.getUserByIdSync(actor.id) ?: return@withTransaction TaskActionResult.NOT_ALLOWED
            if (!TaskPermissions.canWork(freshActor, task)) {
                return@withTransaction TaskActionResult.NOT_ALLOWED
            }
            if (task.status != TaskStatus.IN_PROGRESS) {
                return@withTransaction TaskActionResult.INVALID_STATE
            }
            if (task.openToAll && task.taskMode != TaskMode.FLEXIBLE_WEEKLY) {
                val released = task.copy(
                    status = TaskStatus.TODO,
                    assignedToUserId = "",
                    assignedToUserName = "",
                    reminderGeneration = task.reminderGeneration + 1
                )
                taskDao.updateTask(released)
                TaskActionResult.SUCCESS
            } else {
                taskDao.updateTask(task.copy(
                    status = TaskStatus.TODO,
                    openToAll = false
                ))
                TaskActionResult.SUCCESS
            }
        }

    /**
     * Nộp minh chứng. [proofUrl] là danh sách đường dẫn ảnh (đã chép vào bộ nhớ của app),
     * ngăn cách bằng dấu phẩy - bắt buộc có ít nhất 1 ảnh.
     */
    suspend fun submitTaskProof(taskId: String, proofUrl: String, note: String, actor: User): TaskActionResult {
        if (proofUrl.split(",").none { it.isNotBlank() }) return TaskActionResult.NO_PROOF

        // Đọc + kiểm tra quyền + tăng submissionRevision + ghi thông báo hộp thư trong cùng một transaction:
        // 2 lần bấm "Gửi" liên tiếp không tạo 2 lượt nộp, và không ai chen vào giữa lúc kiểm tra và lúc ghi.
        val res = ServiceLocale.localizedContext(context)
        var result = TaskActionResult.SUCCESS
        var oldProofImages: List<String> = emptyList()
        var pendingPush: PendingPush? = null
        val updatedTask = database.withTransaction<Task?> {
            val freshActor = userDao.getUserByIdSync(actor.id)
            if (freshActor == null) {
                result = TaskActionResult.NOT_ALLOWED
                return@withTransaction null
            }
            val task = taskDao.getTaskById(taskId)
            val submittedDay = workDay()
            val hasReviewer = task != null && (
                freshActor.role != UserRole.ADMIN || hasOtherAdminInFamily(task.familyId, freshActor.id)
                )
            when {
                task == null -> {
                    result = TaskActionResult.NOT_FOUND
                    null
                }
                !TaskPermissions.canWork(freshActor, task, hasReviewer) -> {
                    result = TaskActionResult.NOT_ALLOWED
                    null
                }
                task.status !in SUBMITTABLE_STATUSES && !(task.isFlexibleWeekly && task.status == TaskStatus.PENDING_APPROVAL) -> {
                    result = TaskActionResult.INVALID_STATE
                    null
                }
                task.isFlexibleWeekly && database.taskApprovalDao().hasApprovedWorkOnDay(task.id, freshActor.id, submittedDay) -> {
                    result = TaskActionResult.DAILY_LIMIT_REACHED
                    null
                }
                else -> {
                    // Việc linh hoạt giữ từng lượt riêng, không ghi đè ảnh của ngày đang chờ duyệt.
                    val isUnassigned = task.assignedToUserId.isEmpty()
                    val bound = task.copy(
                        assignedToUserId = if (isUnassigned) freshActor.id else task.assignedToUserId,
                        assignedToUserName = if (isUnassigned) freshActor.name else task.assignedToUserName,
                        reminderGeneration = if (isUnassigned) task.reminderGeneration + 1 else task.reminderGeneration
                    )
                    val updated = if (task.isFlexibleWeekly) {
                        ensureLegacyFlexibleSubmissionInTx(task)
                        val submissions = database.taskSubmissionDao()
                        val pending = submissions.pending(task.id, bound.reminderGeneration, freshActor.id)
                        if (pending.any { it.workEpochDay == submittedDay }) {
                            result = TaskActionResult.DAILY_LIMIT_REACHED
                            return@withTransaction null
                        }
                        if (task.completedCount + pending.size >= task.targetCount) {
                            result = TaskActionResult.INVALID_STATE
                            return@withTransaction null
                        }
                        val revision = maxOf(task.submissionRevision, submissions.maxRevision(task.id)) + 1
                        submissions.insert(TaskSubmission(
                            taskId = task.id, revision = revision, familyId = task.familyId,
                            userId = freshActor.id, workerName = freshActor.name,
                            generation = bound.reminderGeneration, workEpochDay = submittedDay,
                            proofImageUrl = proofUrl, proofNote = note.trim(), points = task.points,
                            submittedAt = clock.millis()
                        ))
                        refreshFlexibleTaskInTx(bound.copy(openToAll = false))
                    } else {
                        oldProofImages = task.getProofImageList()
                        bound.copy(
                            status = TaskStatus.PENDING_APPROVAL,
                            proofImageUrl = proofUrl, proofNote = note.trim(),
                            proofSubmittedEpochDay = submittedDay,
                            openToAll = task.openToAll || isUnassigned,
                            submissionRevision = task.submissionRevision + 1
                        ).also { taskDao.updateTask(it) }
                    }

                    val recipients = userDao.getUsersByRoleSync(updated.familyId, UserRole.ADMIN)
                        .map { it.id }
                        .toMutableSet()
                    if (updated.createdByUserId.isNotEmpty()) recipients.add(updated.createdByUserId)
                    recipients.remove(freshActor.id)

                    pendingPush = insertNotificationsInTx(
                        recipients.toList(),
                        res.getString(R.string.tk_noti_proof_title),
                        res.getString(R.string.tk_noti_proof_message, freshActor.name, updated.title)
                    )
                    updated
                }
            }
        } ?: return result

        // Nếu đây là lần nộp lại sau khi bị từ chối, dọn các file ảnh minh chứng cũ không còn dùng
        val newProofSet = updatedTask.getProofImageList().toSet()
        val staleProofs = oldProofImages.filter { it !in newProofSet }
        if (staleProofs.isNotEmpty()) {
            deleteProofFilesSafely(staleProofs)
        }

        sendSystemPushSafely(pendingPush)
        return TaskActionResult.SUCCESS
    }

    // ─────────────────────────── Bố/Mẹ duyệt ───────────────────────────

    suspend fun approveTask(task: Task, actor: User): TaskActionResult {
        // Kiểm tra quyền + submissionRevision + đổi trạng thái + cộng điểm + ghi thông báo trong CÙNG một transaction:
        // quyền được xét trên lượt nộp ĐANG có trong DB (không phải bản cũ trên màn hình), và
        // lỗi ở bất kỳ bước nào thì rollback toàn bộ, không có chuyện "đã duyệt nhưng chưa cộng điểm".
        val res = ServiceLocale.localizedContext(context)
        var denied: TaskActionResult? = null
        var pendingPush: PendingPush? = null
        database.withTransaction<Task?> {
            val freshActor = userDao.getUserByIdSync(actor.id)
            val currentTask = taskDao.getTaskById(task.id)
            if (currentTask?.isFlexibleWeekly == true) {
                val review = reviewFlexibleInTx(currentTask, task, freshActor, approve = true, res = res)
                denied = review.result
                pendingPush = review.push
                return@withTransaction review.task
            }
            denied = reviewError(freshActor, currentTask, task)
            if (denied != null) return@withTransaction null

            val verifiedTask = currentTask!!
            val targetUserId = verifiedTask.assignedToUserId
            val rowsUpdated = taskDao.updateTaskStatusConditional(task.id,
                TaskStatus.PENDING_APPROVAL, TaskStatus.COMPLETED)
            if (rowsUpdated <= 0) return@withTransaction null
            recordApprovalInTx(verifiedTask)
            if (targetUserId.isNotEmpty() && verifiedTask.points > 0) {
                userDao.addPoints(targetUserId, verifiedTask.points)
                pendingPush = insertNotificationsInTx(listOf(targetUserId),
                    res.getString(R.string.tk_noti_approved_title),
                    res.getString(R.string.tk_noti_approved_message, verifiedTask.points, verifiedTask.title))
            }
            verifiedTask.copy(status = TaskStatus.COMPLETED)
        } ?: return denied ?: TaskActionResult.INVALID_STATE

        // Thông báo đẩy hệ thống là việc ngoài DB nên chỉ gửi sau khi transaction đã commit
        sendSystemPushSafely(pendingPush)
        return TaskActionResult.SUCCESS
    }

    suspend fun rejectTask(task: Task, actor: User): TaskActionResult {
        // Kiểm tra quyền + submissionRevision + đổi trạng thái + lưu thông báo hộp thư trong cùng 1 transaction.
        // Chỉ từ chối khi đang PENDING_APPROVAL. Việc chung ("ai làm cũng được") bị từ chối
        // thì trả lại cho cả nhà - ai cũng làm lại được, không chỉ người vừa nộp.
        val res = ServiceLocale.localizedContext(context)
        var denied: TaskActionResult? = null
        var pendingPush: PendingPush? = null
        database.withTransaction<Task?> {
            val freshActor = userDao.getUserByIdSync(actor.id)
            val currentTask = taskDao.getTaskById(task.id)
            if (currentTask?.isFlexibleWeekly == true) {
                val review = reviewFlexibleInTx(currentTask, task, freshActor, approve = false, res = res)
                denied = review.result
                pendingPush = review.push
                return@withTransaction review.task
            }
            denied = reviewError(freshActor, currentTask, task)
            if (denied != null) return@withTransaction null
            val rowsUpdated = taskDao.updateTaskStatusConditional(
                taskId = task.id,
                expectedStatus = TaskStatus.PENDING_APPROVAL,
                newStatus = TaskStatus.REJECTED
            )
            if (rowsUpdated <= 0) return@withTransaction null
            val current = taskDao.getTaskById(task.id) ?: return@withTransaction null
            val submitterId = current.assignedToUserId
            val rejectedTask = if (current.openToAll && current.taskMode != TaskMode.FLEXIBLE_WEEKLY) {
                val released = current.copy(assignedToUserId = "", assignedToUserName = "",
                    reminderGeneration = current.reminderGeneration + 1)
                taskDao.updateTask(released)
                released
            } else {
                current.copy(openToAll = false)
                    .also { taskDao.updateTask(it) }
            }
            if (submitterId.isNotEmpty()) {
                pendingPush = insertNotificationsInTx(
                    listOf(submitterId),
                    res.getString(R.string.tk_noti_rejected_title),
                    res.getString(R.string.tk_noti_rejected_message, rejectedTask.title)
                )
            }
            rejectedTask
        } ?: return denied ?: TaskActionResult.INVALID_STATE

        sendSystemPushSafely(pendingPush)
        return TaskActionResult.SUCCESS
    }

    // ─────────────────────────── Bố/Mẹ sửa / hủy việc giao nhầm ───────────────────────────

    /**
     * Sửa nhiệm vụ khi chưa ai nộp minh chứng (Chưa làm / Đang làm / Bị từ chối).
     * - [assigneeId] rỗng / null = giao cho cả nhà (`openToAll = true`).
     * - Khi [assigneeId] không đổi so với `current.assignedToUserId` và [openToAll] không truyền (`null`),
     *   giữ nguyên `current.openToAll` để việc chung đã có người bấm "Bắt đầu" không bị biến thành việc riêng
     *   chỉ vì Bố/Mẹ chỉnh sửa tiêu đề, mô tả, điểm hoặc hạn chót.
     * - Khi muốn chủ động chuyển việc chung đang do 1 người giữ thành việc riêng của chính người đó,
     *   truyền `openToAll = false`.
     * - Đổi sang người làm khác (hoặc đổi từ có người nhận về cả nhà) -> việc về lại "Chưa làm", xóa minh chứng cũ,
     *   báo cho người mới và người cũ.
     */
    suspend fun updateTask(
        taskId: String,
        title: String,
        description: String,
        assigneeId: String?,
        priority: TaskPriority,
        points: Int,
        deadlineTimestamp: Long,
        actor: User,
        openToAll: Boolean? = null,
        targetCount: Int? = null,
        reminderLeadMinutes: Int? = null
    ): TaskActionResult {
        val newAssigneeId = assigneeId.orEmpty()

        // Đọc + kiểm tra + ghi + tạo thông báo hộp thư trong 1 transaction: không sửa chồng lên lúc con vừa nộp minh chứng.
        // Thứ tự kiểm tra: có việc không -> có quyền sửa không -> còn sửa được không -> dữ liệu mới có hợp lệ không
        // (người không có quyền luôn nhận NOT_ALLOWED, không bị lộ lỗi dữ liệu).
        val res = ServiceLocale.localizedContext(context)
        var result = TaskActionResult.SUCCESS
        var before: Task? = null
        var newAssignee: User? = null
        val pendingPushes = mutableListOf<PendingPush>()
        val after = database.withTransaction<Task?> {
            val freshActor = userDao.getUserByIdSync(actor.id)
            if (freshActor == null) {
                result = TaskActionResult.NOT_ALLOWED
                return@withTransaction null
            }
            val task = taskDao.getTaskById(taskId)
            if (newAssigneeId.isNotEmpty()) newAssignee = userDao.getUserByIdSync(newAssigneeId)
            val hasReviewerForNewAssignee = newAssignee != null && (
                newAssignee!!.role != UserRole.ADMIN || hasOtherAdminInFamily(freshActor.familyId, newAssignee!!.id)
                )
            val actionClock = clock
            val now = actionClock.millis()
            val nextTargetCount = targetCount ?: task?.targetCount ?: 1
            val nextLeadMinutes = reminderLeadMinutes ?: task?.reminderLeadMinutes ?: Task.DEFAULT_REMINDER_LEAD_MINUTES
            val error = when {
                task == null -> TaskActionResult.NOT_FOUND
                !TaskPermissions.canManage(freshActor, task) -> TaskActionResult.NOT_ALLOWED
                task.status !in TaskPermissions.EDITABLE_STATUSES -> TaskActionResult.INVALID_STATE
            task.taskMode == TaskMode.FLEXIBLE_WEEKLY && newAssigneeId.isBlank() ->
                TaskActionResult.INVALID_INPUT
                task.completedCount > 0 && !task.openToAll && newAssigneeId != task.assignedToUserId ->
                    TaskActionResult.INVALID_STATE
                title.isBlank() || points !in 0..MAX_TASK_POINTS -> TaskActionResult.INVALID_INPUT
                !isValidTaskModeConfig(task.taskMode, nextTargetCount, nextLeadMinutes) ->
                    TaskActionResult.INVALID_INPUT
                task.taskMode == TaskMode.FLEXIBLE_WEEKLY && nextTargetCount < task.completedCount ->
                    TaskActionResult.INVALID_INPUT
                deadlineTimestamp < 0L ||
                    (deadlineTimestamp != task.deadlineTimestamp && deadlineTimestamp in 1..now) ->
                    TaskActionResult.INVALID_INPUT
                newAssigneeId.isNotEmpty() &&
                    !TaskPermissions.canAssignTo(freshActor, newAssignee, hasReviewerForNewAssignee) ->
                    TaskActionResult.INVALID_INPUT
                else -> null
            }
            if (error != null) {
                result = error
                return@withTransaction null
            }
            val current = task!!
            before = current
            val assigneeChanged = newAssigneeId != current.assignedToUserId
            val planningChanged = assigneeChanged || deadlineTimestamp != current.deadlineTimestamp || nextTargetCount != current.targetCount
            if (current.isFlexibleWeekly && planningChanged && deadlineTimestamp != 0L) {
                val remaining = (nextTargetCount - current.completedCount).coerceAtLeast(0)
                val creditedDays = database.taskApprovalDao()
                    .getApprovedWorkDays(current.id, newAssigneeId).toSet()
                if (FlexibleWorkDates.countAvailable(now, deadlineTimestamp, actionClock.zone, creditedDays, remaining) < remaining) {
                    result = TaskActionResult.INSUFFICIENT_WORK_DAYS
                    return@withTransaction null
                }
            }
            val nextOpenToAll = when {
                newAssigneeId.isEmpty() -> true
                openToAll != null -> openToAll
                !assigneeChanged -> current.openToAll
                else -> false
            }
            val updated = current.copy(
                title = title.trim(),
                description = description.trim(),
                priority = priority,
                points = points,
                deadlineTimestamp = deadlineTimestamp,
                assignedToUserId = newAssigneeId,
                assignedToUserName = newAssignee?.name.orEmpty(),
                status = when {
                    current.taskMode == TaskMode.FLEXIBLE_WEEKLY && current.completedCount >= nextTargetCount ->
                        TaskStatus.COMPLETED
                    assigneeChanged -> TaskStatus.TODO
                    else -> current.status
                },
                proofImageUrl = if (assigneeChanged) "" else current.proofImageUrl,
                proofNote = if (assigneeChanged) "" else current.proofNote,
                openToAll = if (current.taskMode == TaskMode.FLEXIBLE_WEEKLY) false else nextOpenToAll,
                targetCount = nextTargetCount,
                reminderLeadMinutes = nextLeadMinutes,
                reminderGeneration = if (assigneeChanged) current.reminderGeneration + 1 else current.reminderGeneration
            )
            taskDao.updateTask(updated)

            if (assigneeChanged) {
                val newReceivers = receiversOf(updated).filter { it != freshActor.id }
                insertNotificationsInTx(
                    newReceivers,
                    res.getString(R.string.tk_noti_new_title),
                    res.getString(
                        if (updated.assignedToUserId.isNotEmpty()) R.string.tk_noti_new_message else R.string.tk_noti_new_all_message,
                        updated.title,
                        updated.points
                    )
                )?.let { pendingPushes.add(it) }

                val oldReceivers = receiversOf(current).filter { it != freshActor.id && it !in newReceivers }
                insertNotificationsInTx(
                    oldReceivers,
                    res.getString(R.string.tk_noti_cancelled_title),
                    res.getString(R.string.tk_noti_reassigned_message, current.title)
                )?.let { pendingPushes.add(it) }
            }
            updated
        } ?: return result

        // Dọn ảnh minh chứng cũ và gửi thông báo đẩy sau khi transaction đã commit
        val old = before
        if (old != null && !old.isFlexibleWeekly && old.assignedToUserId != after.assignedToUserId) {
            val oldProofs = old.getProofImageList()
            if (oldProofs.isNotEmpty()) {
                deleteProofFilesSafely(oldProofs)
            }
        }
        pendingPushes.forEach { sendSystemPushSafely(it) }
        return TaskActionResult.SUCCESS
    }

    /**
     * Hủy nhiệm vụ chưa hoàn thành: xóa nhiệm vụ + cảm xúc + ảnh minh chứng của nó, báo cho người được giao.
     * Báo thức nhắc hạn tự hủy (DeadlineReminderScheduler theo dõi bảng tasks).
     */
    suspend fun cancelTask(taskId: String, actor: User): TaskActionResult {
        val res = ServiceLocale.localizedContext(context)
        var result = TaskActionResult.SUCCESS
        var pendingPush: PendingPush? = null
        var submissionProofs: List<String> = emptyList()
        val cancelled = database.withTransaction<Task?> {
            val freshActor = userDao.getUserByIdSync(actor.id)
            if (freshActor == null) {
                result = TaskActionResult.NOT_ALLOWED
                return@withTransaction null
            }
            val task = taskDao.getTaskById(taskId)
            val error = when {
                task == null -> TaskActionResult.NOT_FOUND
                !TaskPermissions.canManage(freshActor, task) -> TaskActionResult.NOT_ALLOWED
                task.status !in TaskPermissions.CANCELLABLE_STATUSES -> TaskActionResult.INVALID_STATE
                else -> null
            }
            if (error != null) {
                result = error
                return@withTransaction null
            }
            val current = task!!
            val receivers = receiversOf(current).filter { it != freshActor.id }
            submissionProofs = database.taskSubmissionDao().getForTask(current.id)
                .flatMap { it.proofImageUrl.split(",").filter(String::isNotBlank) }
            taskReactionDao.deleteReactionsOfTask(current.id)
            taskDao.deleteTask(current)
            pendingPush = insertNotificationsInTx(
                receivers,
                res.getString(R.string.tk_noti_cancelled_title),
                res.getString(R.string.tk_noti_cancelled_message, current.title)
            )
            current
        } ?: return result

        // Xóa đúng bộ ảnh minh chứng gắn với bản ghi vừa xóa trong transaction
        val proofPaths = (cancelled.getProofImageList() + submissionProofs).distinct()
        if (proofPaths.isNotEmpty()) {
            deleteProofFilesSafely(proofPaths)
        }

        sendSystemPushSafely(pendingPush)
        return TaskActionResult.SUCCESS
    }

    // ─────────────────────────── Các lượt minh chứng linh hoạt ───────────────────────────

    private data class FlexibleReview(
        val result: TaskActionResult,
        val task: Task? = null,
        val push: PendingPush? = null
    )

    /** Tương thích bản chụp pending cũ; migration thật đã chuyển dữ liệu này khi mở DB. */
    private suspend fun ensureLegacyFlexibleSubmissionInTx(task: Task) {
        if (task.status != TaskStatus.PENDING_APPROVAL || task.submissionRevision <= 0) return
        val dao = database.taskSubmissionDao()
        if (dao.get(task.id, task.submissionRevision) != null) return
        dao.insert(TaskSubmission(task.id, task.submissionRevision, task.familyId,
            task.assignedToUserId, task.assignedToUserName, task.reminderGeneration,
            task.proofSubmittedEpochDay, task.proofImageUrl, task.proofNote, task.points, 0L))
    }

    /** Task chỉ là tổng tiến độ + lượt chờ đầu tiên; queue luôn là nguồn dữ liệu của từng lần duyệt. */
    private suspend fun refreshFlexibleTaskInTx(
        task: Task, reviewed: TaskSubmission? = null, rejected: Boolean = false
    ): Task {
        val pending = database.taskSubmissionDao().pending(task.id, task.reminderGeneration, task.assignedToUserId)
        val complete = task.completedCount >= task.targetCount
        val displayed = pending.firstOrNull() ?: reviewed?.takeIf { rejected || complete }
        val updated = task.copy(
            status = when {
                complete -> TaskStatus.COMPLETED
                pending.isNotEmpty() -> TaskStatus.PENDING_APPROVAL
                rejected -> TaskStatus.REJECTED
                else -> TaskStatus.TODO
            },
            pendingSubmissionCount = pending.size,
            submissionRevision = displayed?.revision ?: reviewed?.revision ?: task.submissionRevision,
            proofImageUrl = displayed?.proofImageUrl.orEmpty(),
            proofNote = displayed?.proofNote.orEmpty(),
            proofSubmittedEpochDay = displayed?.workEpochDay ?: task.proofSubmittedEpochDay,
            openToAll = false
        )
        taskDao.updateTask(updated)
        return updated
    }

    private suspend fun reviewFlexibleInTx(
        task: Task, screen: Task, actor: User?, approve: Boolean, res: Context
    ): FlexibleReview {
        if (!TaskPermissions.canReview(actor, task)) return FlexibleReview(TaskActionResult.NOT_ALLOWED)
        if (task.status != TaskStatus.PENDING_APPROVAL || task.assignedToUserId.isBlank() ||
            task.completedCount >= task.targetCount || screen.submissionRevision <= 0) {
            return FlexibleReview(TaskActionResult.INVALID_STATE)
        }
        ensureLegacyFlexibleSubmissionInTx(task)
        val dao = database.taskSubmissionDao()
        val submission = dao.get(task.id, screen.submissionRevision)
            ?: return FlexibleReview(TaskActionResult.INVALID_STATE)
        if (submission.status != SubmissionStatus.PENDING || submission.generation != task.reminderGeneration ||
            submission.userId != task.assignedToUserId || screen.assignedToUserId != submission.userId ||
            screen.proofImageUrl != submission.proofImageUrl ||
            screen.proofSubmittedEpochDay != submission.workEpochDay) {
            return FlexibleReview(TaskActionResult.INVALID_STATE)
        }
        if (approve && submission.workEpochDay >= 0 && database.taskApprovalDao()
                .hasApprovedWorkOnDay(task.id, submission.userId, submission.workEpochDay)) {
            return FlexibleReview(TaskActionResult.DAILY_LIMIT_REACHED)
        }
        val status = if (approve) SubmissionStatus.APPROVED else SubmissionStatus.REJECTED
        if (dao.review(task.id, submission.revision, status.name, clock.millis(), actor!!.id) != 1) {
            return FlexibleReview(TaskActionResult.INVALID_STATE)
        }
        val next = task.copy(completedCount = task.completedCount + if (approve) 1 else 0)
        if (approve) {
            recordApprovalInTx(submission.asReviewTask(task))
            if (submission.points > 0) userDao.addPoints(submission.userId, submission.points)
        }
        val updated = refreshFlexibleTaskInTx(next, submission, rejected = !approve)
        val title: String
        val message: String
        if (!approve) {
            title = res.getString(R.string.tk_noti_rejected_title)
            message = res.getString(R.string.tk_noti_rejected_message, task.title)
        } else if (updated.status == TaskStatus.COMPLETED) {
            title = res.getString(R.string.tk_noti_approved_title)
            message = res.getString(R.string.tk_noti_flex_completed_message,
                updated.completedCount, task.targetCount, task.title, submission.points)
        } else {
            title = res.getString(R.string.tk_noti_flex_progress_title)
            message = res.getString(R.string.tk_noti_flex_progress_message,
                updated.completedCount, task.targetCount, task.title, submission.points, updated.remainingCount)
        }
        return FlexibleReview(TaskActionResult.SUCCESS, updated,
            insertNotificationsInTx(listOf(submission.userId), title, message))
    }

    // ─────────────────────────── Tiện ích ───────────────────────────

    private fun isValidTaskModeConfig(
        taskMode: TaskMode,
        targetCount: Int,
        reminderLeadMinutes: Int
    ): Boolean {
        if (reminderLeadMinutes !in Task.ALLOWED_REMINDER_LEAD_MINUTES) return false
        return when (taskMode) {
            TaskMode.FIXED -> targetCount == 1
            TaskMode.FLEXIBLE_WEEKLY -> targetCount in Task.MIN_FLEXIBLE_TARGET_COUNT..Task.MAX_FLEXIBLE_TARGET_COUNT
        }
    }

    /** Chỉ gọi sau khi cập nhật trạng thái thành công, bên trong transaction duyệt. */
    private suspend fun recordApprovalInTx(task: Task) {
        database.taskApprovalDao().insert(TaskApproval(
            taskId = task.id,
            submissionRevision = task.submissionRevision,
            familyId = task.familyId,
            userId = task.assignedToUserId,
            points = task.points,
            taskCreatedAt = task.createdAt,
            approvedAt = clock.millis(),
            workerName = userDao.getUserByIdSync(task.assignedToUserId)?.name.orEmpty(),
            workEpochDay = if (task.isFlexibleWeekly) task.proofSubmittedEpochDay else -1L
        ))
    }

    private suspend fun hasOtherAdminInFamily(familyId: String, excludeUserId: String): Boolean =
        userDao.getUsersByRoleSync(familyId, UserRole.ADMIN).any { it.id != excludeUserId }

    /**
     * Lỗi khi duyệt / từ chối [task] (đọc trong transaction), hoặc null nếu được phép.
     * So sánh [Task.submissionRevision] (và người thực hiện / đường dẫn ảnh) trên [screenTask]
     * với bản ghi hiện tại trong DB: nếu đã có lượt nộp mới xen giữa (kể cả khi dùng lại cùng đường dẫn ảnh)
     * hoặc [screenTask] là bản chụp từ trước lúc nộp (`submissionRevision == 0`), trả về INVALID_STATE
     * để tránh duyệt/từ chối nhầm lượt nộp chưa xem.
     */
    private fun reviewError(actor: User?, task: Task?, screenTask: Task): TaskActionResult? = when {
        actor == null -> TaskActionResult.NOT_ALLOWED
        task == null -> TaskActionResult.NOT_FOUND
        !TaskPermissions.canReview(actor, task) -> TaskActionResult.NOT_ALLOWED
        task.status != TaskStatus.PENDING_APPROVAL -> TaskActionResult.INVALID_STATE
        task.assignedToUserId.isBlank() -> TaskActionResult.INVALID_STATE
        task.isFlexibleWeekly && task.completedCount >= task.targetCount -> TaskActionResult.INVALID_STATE
        task.submissionRevision <= 0 || screenTask.submissionRevision != task.submissionRevision ->
            TaskActionResult.INVALID_STATE
        screenTask.assignedToUserId != task.assignedToUserId ->
            TaskActionResult.INVALID_STATE
        screenTask.proofImageUrl != task.proofImageUrl ->
            TaskActionResult.INVALID_STATE
        else -> null
    }

    /** Người liên quan tới 1 việc: người được giao, hoặc cả nhà trừ người giao nếu là việc chung. */
    private suspend fun receiversOf(task: Task): List<String> =
        if (task.assignedToUserId.isNotEmpty()) listOf(task.assignedToUserId)
        else userDao.getUsersByFamilySync(task.familyId).map { it.id }.filter { it != task.createdByUserId }

    /** Lưu thông báo "nhiệm vụ mới" vào hộp thư trong transaction và trả về thông tin push hệ thống. */
    private suspend fun insertNewTaskNotificationsInTx(task: Task, res: Context): PendingPush? =
        insertNotificationsInTx(
            receiversOf(task),
            res.getString(R.string.tk_noti_new_title),
            res.getString(
                if (task.assignedToUserId.isNotEmpty()) R.string.tk_noti_new_message else R.string.tk_noti_new_all_message,
                task.title,
                task.points
            )
        )

    /** Lưu thông báo vào bảng notifications (gọi bên trong transaction) và trả về thông tin push. */
    private suspend fun insertNotificationsInTx(userIds: List<String>, title: String, message: String): PendingPush? {
        val receivers = userIds.filter { it.isNotBlank() }.distinct()
        if (receivers.isEmpty()) return null
        val now = System.currentTimeMillis()
        notificationDao.insertNotifications(
            receivers.map { userId ->
                NotificationItem(
                    id = UUID.randomUUID().toString(),
                    userId = userId,
                    title = title,
                    message = message,
                    timestamp = now
                )
            }
        )
        return PendingPush(title, message)
    }

    /** Gửi thông báo đẩy hệ thống sau khi DB đã commit; phân tách lỗi dự kiến và lỗi bất ngờ, có ghi log rõ ràng. */
    private fun sendSystemPushSafely(pendingPush: PendingPush?) {
        if (pendingPush == null) return
        deliverCommittedSystemNotification(
            post = { systemPushSender(pendingPush.title, pendingPush.message) },
            onExpectedFailure = { error -> onExpectedPushFailure(pendingPush.title, error) },
            onUnexpectedFailure = { error -> onUnexpectedPushFailure(pendingPush.title, error) }
        )
    }

    /** Xóa file ảnh minh chứng cũ sau khi DB đã commit, không để việc hủy coroutine hay lỗi I/O làm hỏng kết quả. */
    private suspend fun deleteProofFilesSafely(paths: List<String>) {
        if (paths.isEmpty()) return
        withContext(NonCancellable) {
            try {
                proofImageStorage.delete(paths)
            } catch (error: Exception) {
                Log.w(TAG, "Proof files cleanup failed after DB commit", error)
            }
        }
    }
}
