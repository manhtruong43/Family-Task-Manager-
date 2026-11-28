package com.family.taskmanager.ui.home

import android.net.Uri
import android.database.sqlite.SQLiteException
import android.util.Log
import com.family.taskmanager.data.repository.RecurringScheduleRepository
import com.family.taskmanager.data.repository.CreationRequestStatus
import androidx.lifecycle.SavedStateHandle
import com.family.taskmanager.ui.task.UnifiedRecurringDraftStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.family.taskmanager.data.model.FamilyGroup
import com.family.taskmanager.data.model.Task
import com.family.taskmanager.data.model.TaskPriority
import com.family.taskmanager.data.model.TaskReaction
import com.family.taskmanager.data.model.TaskSubmission
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import com.family.taskmanager.data.model.TaskStatus
import com.family.taskmanager.data.model.User
import com.family.taskmanager.data.repository.FamilyRepository
import com.family.taskmanager.data.repository.ProofImageStorage
import com.family.taskmanager.data.repository.TaskActionResult
import com.family.taskmanager.data.repository.TaskRepository
import com.family.taskmanager.data.repository.UserRepository
import com.family.taskmanager.data.service.NotificationPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val taskRepository: TaskRepository,
    private val userRepository: UserRepository,
    private val familyRepository: FamilyRepository,
    private val proofImageStorage: ProofImageStorage,
    private val recurringRepository: RecurringScheduleRepository,
    notificationPreferences: NotificationPreferences,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    internal val recurringDraftStore = UnifiedRecurringDraftStore(savedStateHandle)

    val reminderLeadMinutes: StateFlow<Int> = notificationPreferences.reminderLeadMinutes

    private val _currentUserId = MutableStateFlow<String?>(null)
    val activeAccountId: StateFlow<String?> = _currentUserId.asStateFlow()

    val currentUser: StateFlow<User?> = _currentUserId
        .flatMapLatest { id ->
            if (id != null) userRepository.getUser(id) else flowOf(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, replayExpirationMillis = 0), null)

    fun setCurrentUser(user: User) {
        _currentUserId.value = user.id
    }

    fun setCurrentUserId(userId: String?) {
        _currentUserId.value = userId
    }

    val familyGroup: StateFlow<FamilyGroup?> = currentUser
        .flatMapLatest { user ->
            if (user != null && user.familyId.isNotEmpty()) {
                familyRepository.getFamily(user.familyId)
            } else flowOf(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val familyMembers: StateFlow<List<User>> = currentUser
        .flatMapLatest { user ->
            if (user != null && user.familyId.isNotEmpty()) {
                userRepository.getUsersByFamily(user.familyId)
            } else flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val familyTasks: StateFlow<List<Task>> = currentUser
        .flatMapLatest { user ->
            if (user != null && user.familyId.isNotEmpty()) {
                taskRepository.getTasksByFamily(user.familyId)
            } else flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    internal val familyTaskApprovals = familyApprovalState(
        _currentUserId, currentUser, viewModelScope, taskRepository::getApprovalsByFamily
    )

    fun submissionsForTask(taskId: String): Flow<List<TaskSubmission>> = currentUser.flatMapLatest { user ->
        if (user == null || user.familyId.isBlank()) flowOf(emptyList())
        else taskRepository.getSubmissionsByTask(taskId, user.familyId).onStart { emit(emptyList()) }
    }

    /** Đang gửi báo cáo minh chứng (chép ảnh + lưu DB) -> khóa nút Gửi để không bấm 2 lần. */
    private val _isSubmittingProof = MutableStateFlow(false)
    val isSubmittingProof: StateFlow<Boolean> = _isSubmittingProof.asStateFlow()

    /** Đang lưu nhiệm vụ (tạo mới / tạo hàng loạt / sửa) -> giữ khóa nút Lưu kể cả khi xoay màn hình. */
    private val _isSavingTask = MutableStateFlow(false)
    val isSavingTask: StateFlow<Boolean> = _isSavingTask.asStateFlow()

    private val _observedReactionTaskId = MutableStateFlow<String?>(null)
    private var cachedReactionFamilyId: String? = null
    private val reactionFlowsCache = object : LinkedHashMap<String, StateFlow<List<TaskReaction>>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StateFlow<List<TaskReaction>>>?): Boolean =
            size > 64
    }

    /**
     * Luồng cảm xúc ổn định cho nhiệm vụ đang xem ở màn Chi tiết:
     * - Dùng flatMapLatest khi đổi taskId để ngừng theo dõi nhiệm vụ cũ ngay lập tức.
     * - Kết hợp currentUser để khi đổi tài khoản hoặc rời gia đình không giữ lại dữ liệu phiên cũ.
     * - Chỉ chia sẻ bằng stateIn một lần duy nhất trong ViewModel, tránh tạo collector thừa khi recompose.
     */
    val observedTaskReactions: StateFlow<List<TaskReaction>> =
        combine(currentUser, _observedReactionTaskId) { user, taskId ->
            if (user != null && user.familyId.isNotEmpty() && !taskId.isNullOrBlank()) {
                user.familyId to taskId
            } else {
                null
            }
        }
            .distinctUntilChanged()
            .flatMapLatest { contextPair ->
                if (contextPair != null) {
                    taskRepository.getReactionsByTask(contextPair.second)
                } else {
                    flowOf(emptyList())
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun observeTaskReactions(taskId: String): StateFlow<List<TaskReaction>> {
        if (_observedReactionTaskId.value != taskId) {
            _observedReactionTaskId.value = taskId
        }
        return observedTaskReactions
    }

    /**
     * Dùng cho danh sách nhiều thẻ nhiệm vụ trên HomeScreen:
     * giữ cache có giới hạn theo taskId và tự xóa khi đổi gia đình/tài khoản,
     * không tạo lại stateIn mỗi lần Compose recompose và không ghi đè nhiệm vụ đang xem.
     */
    @Synchronized
    fun getTaskReactions(taskId: String): StateFlow<List<TaskReaction>> {
        val currentFamilyId = currentUser.value?.familyId?.takeIf { it.isNotEmpty() }
        if (cachedReactionFamilyId != currentFamilyId) {
            reactionFlowsCache.clear()
            cachedReactionFamilyId = currentFamilyId
        }
        return reactionFlowsCache.getOrPut(taskId) {
            currentUser
                .flatMapLatest { user ->
                    if (user != null && user.familyId.isNotEmpty()) {
                        taskRepository.getReactionsByTask(taskId)
                    } else {
                        flowOf(emptyList())
                    }
                }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
        }
    }

    fun toggleReaction(taskId: String, emoji: String) {
        val user = currentUser.value ?: return
        viewModelScope.launch {
            taskRepository.toggleReaction(taskId, user, emoji)
        }
    }

    fun createTask(
        title: String,
        description: String,
        assignedToUser: User?,
        priority: TaskPriority,
        points: Int,
        deadlineTimestamp: Long,
        taskMode: com.family.taskmanager.data.model.TaskMode = com.family.taskmanager.data.model.TaskMode.FIXED,
        targetCount: Int = 1,
        reminderLeadMinutes: Int = Task.DEFAULT_REMINDER_LEAD_MINUTES,
        abandonedRecurringRequestId: String? = null,
        onResult: (TaskActionResult) -> Unit = {}
    ) = runSaveAction(onResult, abandonedRecurringRequestId) { user ->
        val newTask = Task(
            id = UUID.randomUUID().toString(),
            title = title.trim(),
            description = description.trim(),
            familyId = user.familyId,
            assignedToUserId = assignedToUser?.id ?: "",
            // Để trống khi giao cho tất cả – UI tự hiển thị nhãn đa ngôn ngữ (R.string.task_assign_all)
            assignedToUserName = assignedToUser?.name ?: "",
            createdByUserId = user.id,
            priority = priority,
            status = TaskStatus.TODO,
            points = points,
            deadlineTimestamp = deadlineTimestamp,
            taskMode = taskMode,
            targetCount = if (taskMode == com.family.taskmanager.data.model.TaskMode.FLEXIBLE_WEEKLY) targetCount else 1,
            completedCount = 0,
            reminderLeadMinutes = reminderLeadMinutes
        )
        taskRepository.createTask(newTask, user)
    }

    /**
     * Nộp minh chứng: chép ảnh đã chọn vào bộ nhớ của app trước, rồi mới lưu vào DB.
     * Bắt buộc có ít nhất 1 ảnh chép thành công.
     */
    fun submitTaskProof(
        taskId: String,
        images: List<Uri>,
        note: String,
        onResult: (TaskActionResult) -> Unit = {}
    ) {
        val user = currentUser.value
        if (user == null) {
            onResult(TaskActionResult.NOT_ALLOWED)
            return
        }
        if (images.isEmpty()) {
            onResult(TaskActionResult.NO_PROOF)
            return
        }
        if (_isSubmittingProof.value) return

        viewModelScope.launch {
            _isSubmittingProof.value = true
            try {
                val savedPaths = proofImageStorage.persist(taskId, images)
                if (savedPaths.isEmpty()) {
                    onResult(TaskActionResult.NO_PROOF)
                    return@launch
                }
                val result = taskRepository.submitTaskProof(taskId, savedPaths.joinToString(","), note, user)
                // Nộp thất bại (không có quyền / sai trạng thái) -> dọn ảnh vừa chép để không tốn bộ nhớ
                if (result != TaskActionResult.SUCCESS) proofImageStorage.delete(savedPaths)
                onResult(result)
            } finally {
                _isSubmittingProof.value = false
            }
        }
    }

    fun approveTask(task: Task, onResult: (TaskActionResult) -> Unit = {}) =
        runAction(onResult) { user -> taskRepository.approveTask(task, user) }

    fun rejectTask(task: Task, onResult: (TaskActionResult) -> Unit = {}) =
        runAction(onResult) { user -> taskRepository.rejectTask(task, user) }

    /** Chuyển sang "Đang làm" (chỉ người được giao, khi task đang TODO / REJECTED). */
    fun startTask(taskId: String, onResult: (TaskActionResult) -> Unit = {}) =
        runAction(onResult) { user -> taskRepository.startTask(taskId, user) }

    /** Đặt lại về "Chưa làm" (chỉ người được giao, khi task đang IN_PROGRESS). */
    fun resetTaskToTodo(taskId: String, onResult: (TaskActionResult) -> Unit = {}) =
        runAction(onResult) { user -> taskRepository.resetTaskToTodo(taskId, user) }

    /** "Mỗi người đều làm": tạo cho mỗi người trong [assignees] một nhiệm vụ riêng. */
    fun createTaskForEach(
        title: String,
        description: String,
        assignees: List<User>,
        priority: TaskPriority,
        points: Int,
        deadlineTimestamp: Long,
        taskMode: com.family.taskmanager.data.model.TaskMode = com.family.taskmanager.data.model.TaskMode.FIXED,
        targetCount: Int = 1,
        reminderLeadMinutes: Int = Task.DEFAULT_REMINDER_LEAD_MINUTES,
        abandonedRecurringRequestId: String? = null,
        onResult: (TaskActionResult) -> Unit = {}
    ) = runSaveAction(onResult, abandonedRecurringRequestId) { user ->
        val template = Task(
            id = UUID.randomUUID().toString(),
            title = title.trim(),
            description = description.trim(),
            familyId = user.familyId,
            createdByUserId = user.id,
            priority = priority,
            status = TaskStatus.TODO,
            points = points,
            deadlineTimestamp = deadlineTimestamp,
            taskMode = taskMode,
            targetCount = if (taskMode == com.family.taskmanager.data.model.TaskMode.FLEXIBLE_WEEKLY) targetCount else 1,
            completedCount = 0,
            reminderLeadMinutes = reminderLeadMinutes
        )
        taskRepository.createTaskForEach(template, assignees.map { it.id }, user)
    }

    /** Bố/Mẹ sửa việc giao nhầm (chỉ khi chưa ai nộp minh chứng). [assigneeId] rỗng / null = cả nhà. */
    fun updateTask(
        taskId: String,
        title: String,
        description: String,
        assignedToUser: User? = null,
        priority: TaskPriority,
        points: Int,
        deadlineTimestamp: Long,
        assigneeId: String? = assignedToUser?.id,
        openToAll: Boolean? = null,
        targetCount: Int? = null,
        reminderLeadMinutes: Int? = null,
        onResult: (TaskActionResult) -> Unit = {}
    ) = runSaveAction(onResult) { user ->
        taskRepository.updateTask(
            taskId = taskId,
            title = title,
            description = description,
            assigneeId = assigneeId,
            priority = priority,
            points = points,
            deadlineTimestamp = deadlineTimestamp,
            actor = user,
            openToAll = openToAll,
            targetCount = targetCount,
            reminderLeadMinutes = reminderLeadMinutes
        )
    }

    /** Bố/Mẹ hủy việc chưa hoàn thành (ảnh minh chứng được xóa ngay trong TaskRepository.cancelTask). */
    fun cancelTask(taskId: String, onResult: (TaskActionResult) -> Unit = {}) =
        runAction(onResult) { user -> taskRepository.cancelTask(taskId, user) }

    private fun runSaveAction(
        onResult: (TaskActionResult) -> Unit,
        abandonedRecurringRequestId: String? = null,
        action: suspend (User) -> TaskActionResult
    ) {
        val user = currentUser.value
        if (user == null) {
            onResult(TaskActionResult.NOT_ALLOWED)
            return
        }
        if (_isSavingTask.value) return
        viewModelScope.launch {
            _isSavingTask.value = true
            try {
                val result = action(user)
                if (result == TaskActionResult.SUCCESS && abandonedRecurringRequestId != null) {
                    clearAbandonedDraft(user, abandonedRecurringRequestId)
                }
                onResult(result)
            } finally {
                _isSavingTask.value = false
            }
        }
    }

    private suspend fun clearAbandonedDraft(user: User, requestId: String) {
        val draft = recurringDraftStore.get(user.id, user.familyId)
        if (draft?.requestId != requestId) return
        try {
            // Đọc lại trong transaction, không suy diễn từ lỗi hoặc kết quả tra cứu cũ.
            val lookup = recurringRepository.resolveCreationRequest(user, requestId)
            if (lookup.status == CreationRequestStatus.NEW) {
                recurringDraftStore.clear(user.id, user.familyId, requestId)
            }
        } catch (error: SQLiteException) {
            // Nhiệm vụ thường đã lưu thành công; yêu cầu lịch chưa xác minh phải được giữ lại.
            Log.w("HomeViewModel", "Preserving unresolved recurring draft after task save", error)
        }
    }

    private fun runAction(
        onResult: (TaskActionResult) -> Unit,
        action: suspend (User) -> TaskActionResult
    ) {
        val user = currentUser.value
        if (user == null) {
            onResult(TaskActionResult.NOT_ALLOWED)
            return
        }
        viewModelScope.launch { onResult(action(user)) }
    }
}
