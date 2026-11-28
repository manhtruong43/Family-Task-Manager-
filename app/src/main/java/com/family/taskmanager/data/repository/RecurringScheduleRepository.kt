package com.family.taskmanager.data.repository

import android.content.Context
import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.room.withTransaction
import com.family.taskmanager.R
import com.family.taskmanager.data.local.AppDatabase
import com.family.taskmanager.data.local.RecurringScheduleDao
import com.family.taskmanager.data.model.NotificationItem
import com.family.taskmanager.data.model.RecurringAssignmentMode
import com.family.taskmanager.data.model.RecurringCreationRequest
import com.family.taskmanager.data.model.RecurringSchedule
import com.family.taskmanager.data.model.RepeatType
import com.family.taskmanager.data.model.Task
import com.family.taskmanager.data.model.TaskPriority
import com.family.taskmanager.data.model.User
import com.family.taskmanager.data.model.UserRole
import com.family.taskmanager.data.service.ServiceLocale
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Kết quả các thao tác trên lịch trình (UI dịch sang thông báo tương ứng). */
enum class RecurringResult {
    SAVED, ALREADY_CREATED, DELETED, PAUSED, RESUMED, PERSISTENCE_ERROR,
    NOT_ALLOWED, INVALID_TITLE, INVALID_POINTS, NO_DAYS, NOT_FOUND,
    /** Người nhận không hợp lệ, hoặc người được giao tự quản lý lịch trình của mình. */
    INVALID_ASSIGNEE, INVALID_CONFIGURATION
}

enum class CreationRequestStatus { NEW, COMMITTED, NOT_FOUND, NOT_ALLOWED }

data class RecurringCreationLookup(
    val status: CreationRequestStatus,
    val schedule: RecurringSchedule? = null
)

/** Dữ liệu form tạo / sửa lịch trình. */
data class RecurringScheduleInput(
    val title: String,
    val description: String,
    val assigneeId: String,         // chỉ chuỗi rỗng mới là lựa chọn "Cả nhà"
    val priority: TaskPriority,
    val points: Int,
    val repeatType: RepeatType,
    val daysOfWeekMask: Int,
    val dueMinuteOfDay: Int,
    val assignmentMode: RecurringAssignmentMode = RecurringAssignmentMode.SHARED,
    val reminderLeadMinutes: Int = Task.DEFAULT_REMINDER_LEAD_MINUTES,
    val taskMode: com.family.taskmanager.data.model.TaskMode = com.family.taskmanager.data.model.TaskMode.FIXED,
    val targetCount: Int = 1,
    val selectedAssigneeIds: List<String> = emptyList()
)

/**
 * Nghiệp vụ "Lịch trình cố định" (Chức năng 6 - Dũng).
 *
 * - Chỉ Admin (Bố/Mẹ) cùng gia đình mới được tạo / sửa / tạm dừng / xóa lịch trình.
 * - generateDueTasks(): với mỗi lịch trình đang bật rơi vào hôm nay mà chưa sinh,
 *   tạo một việc chung hoặc một việc riêng cho từng người hợp lệ (id cố định theo kỳ/người),
 *   rồi báo cho người được giao. Được gọi khi mở app và lúc 00:01 mỗi đêm.
 * - Chỉ sinh cho HÔM NAY, không sinh bù những ngày điện thoại không mở app.
 */
@Singleton
class RecurringScheduleRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val notificationRepository: NotificationRepository
) {
    private val dao: RecurringScheduleDao = database.recurringScheduleDao()
    private val generateMutex = Mutex()

    /**
     * Đồng hồ dùng để xác định "hôm nay" và "bây giờ". Mặc định là giờ của máy;
     * test gán một đồng hồ cố định để kết quả không phụ thuộc lúc chạy (vd: gần nửa đêm).
     */
    private var clockOverride: Clock? = null
    internal var clock: Clock
        get() = clockOverride ?: Clock.systemDefaultZone()
        set(value) { clockOverride = value }

    /** Điểm phát push sau commit, tách riêng để kiểm tra lỗi dịch vụ hệ thống. */
    internal var systemPushSender: (title: String, message: String) -> Unit = { title, message ->
        notificationRepository.postNotification(title, message, NotificationRepository.Kind.TASK)
    }

    private fun zone(): ZoneId = clock.zone
    private fun today(): LocalDate = LocalDate.now(clock)
    private fun nowMillis(): Long = clock.millis()

    fun observeSchedules(familyId: String): Flow<List<RecurringSchedule>> =
        dao.observeByFamily(familyId)

    /** Đối chiếu trước khi cho sửa bản nháp khôi phục; không thay đổi lịch đã lưu. */
    suspend fun resolveCreationRequest(actor: User, requestId: String): RecurringCreationLookup =
        database.withTransaction {
            val freshActor = freshManager(actor)
                ?: return@withTransaction RecurringCreationLookup(CreationRequestStatus.NOT_ALLOWED)
            val receipt = dao.getCreationRequest(requestId)
                ?: return@withTransaction RecurringCreationLookup(CreationRequestStatus.NEW)
            if (receipt.actorId != freshActor.id || receipt.familyId != freshActor.familyId) {
                return@withTransaction RecurringCreationLookup(CreationRequestStatus.NOT_ALLOWED)
            }
            val schedule = dao.getById(receipt.scheduleId)
                ?: return@withTransaction RecurringCreationLookup(CreationRequestStatus.NOT_FOUND)
            if (schedule.familyId != freshActor.familyId) {
                return@withTransaction RecurringCreationLookup(CreationRequestStatus.NOT_ALLOWED)
            }
            val members = database.userDao().getUsersByFamilySync(freshActor.familyId)
            RecurringCreationLookup(CreationRequestStatus.COMMITTED, schedule.withCurrentManager(members))
        }

    // ─────────────────────────── Quản lý lịch trình (Admin) ───────────────────────────

    suspend fun saveSchedule(
        actor: User,
        editingId: String?,
        input: RecurringScheduleInput,
        creationRequestId: String = UUID.randomUUID().toString()
    ): RecurringResult {
        val result = database.withTransaction {
            val freshActor = freshManager(actor) ?: return@withTransaction RecurringResult.NOT_ALLOWED

            if (editingId == null) {
                if (creationRequestId.isBlank()) return@withTransaction RecurringResult.NOT_ALLOWED
                val receipt = dao.getCreationRequest(creationRequestId)
                if (receipt != null) {
                    // Kiểm tra phiên hiện tại trước khi trả kết quả cũ; không sửa lịch khi phát lại yêu cầu.
                    if (receipt.actorId != freshActor.id || receipt.familyId != freshActor.familyId) {
                        return@withTransaction RecurringResult.NOT_ALLOWED
                    }
                    val committed = dao.getById(receipt.scheduleId)
                        ?: return@withTransaction RecurringResult.NOT_FOUND
                    if (committed.familyId != freshActor.familyId) return@withTransaction RecurringResult.NOT_ALLOWED
                    return@withTransaction RecurringResult.ALREADY_CREATED
                }
            }

            val title = input.title.trim().take(RecurringSchedule.MAX_TITLE_LENGTH)
            if (title.isBlank()) return@withTransaction RecurringResult.INVALID_TITLE
            if (input.points !in 1..RecurringSchedule.MAX_POINTS) return@withTransaction RecurringResult.INVALID_POINTS
            val mask = input.daysOfWeekMask and RecurringSchedule.ALL_DAYS_MASK
            val flexible = input.taskMode == com.family.taskmanager.data.model.TaskMode.FLEXIBLE_WEEKLY
            if (!flexible && input.repeatType == RepeatType.WEEKLY && mask == 0) return@withTransaction RecurringResult.NO_DAYS
            if ((flexible && input.targetCount !in Task.MIN_FLEXIBLE_TARGET_COUNT..Task.MAX_FLEXIBLE_TARGET_COUNT) ||
                (!flexible && input.targetCount != 1) ||
                (flexible && input.assigneeId.isEmpty() && input.assignmentMode != RecurringAssignmentMode.EACH_MEMBER) ||
                (flexible && input.dueMinuteOfDay.coerceIn(0, 1439) == 0 && input.targetCount == 7)) {
                return@withTransaction RecurringResult.INVALID_CONFIGURATION
            }

            val stored = editingId?.let { dao.getById(it) }
            if (editingId != null && (stored == null || stored.familyId != freshActor.familyId)) {
                return@withTransaction RecurringResult.NOT_FOUND
            }
            val members = database.userDao().getUsersByFamilySync(freshActor.familyId)
            val existing = stored?.withCurrentManager(members)
            // Kiểm tra lịch cũ trước: người nhận không được đổi chế độ để thoát hạn chế.
            if (existing != null && !existing.canEditBy(freshActor, members)) {
                return@withTransaction RecurringResult.INVALID_ASSIGNEE
            }

            // Đọc lại người nhận trong cùng transaction; không dùng tên/gia đình từ form đã cũ.
            val assignee = input.assigneeId.takeIf { it.isNotEmpty() }?.let { selectedId ->
                val freshAssignee = database.userDao().getUserByIdSync(selectedId)
                if (freshAssignee == null || freshAssignee.id == freshActor.id ||
                    freshAssignee.familyId != freshActor.familyId
                ) {
                    return@withTransaction RecurringResult.INVALID_ASSIGNEE
                }
                freshAssignee
            }
            val selectedIds = input.selectedAssigneeIds.distinct().sorted()
            if (selectedIds.isNotEmpty() && (assignee != null || selectedIds.any { id ->
                    id == freshActor.id || members.none { it.id == id && it.familyId == freshActor.familyId }
                })) return@withTransaction RecurringResult.INVALID_ASSIGNEE
            val draft = RecurringSchedule(
                id = existing?.id ?: UUID.randomUUID().toString(),
                familyId = freshActor.familyId,
                title = title,
                description = input.description.trim().take(RecurringSchedule.MAX_DESCRIPTION_LENGTH),
                assignedToUserId = assignee?.id.orEmpty(),
                assignedToUserName = assignee?.name.orEmpty(),
                priority = input.priority,
                points = input.points,
                repeatType = if (flexible) RepeatType.WEEKLY else input.repeatType,
                daysOfWeekMask = if (flexible) 1 else if (input.repeatType == RepeatType.WEEKLY) mask else 0,
                dueMinuteOfDay = input.dueMinuteOfDay.coerceIn(0, 24 * 60 - 1),
                isActive = existing?.isActive ?: true,
                createdByUserId = if (existing?.canRecoverManagerBy(freshActor, members) == true) freshActor.id
                    else existing?.createdByUserId ?: freshActor.id,
                createdAt = existing?.createdAt ?: nowMillis(),
                lastGeneratedEpochDay = existing?.lastGeneratedEpochDay ?: -1L,
                assignmentMode = if (assignee == null) input.assignmentMode else RecurringAssignmentMode.SHARED,
                reminderLeadMinutes = input.reminderLeadMinutes
                    .takeIf { it in Task.ALLOWED_REMINDER_LEAD_MINUTES }
                    ?: Task.DEFAULT_REMINDER_LEAD_MINUTES,
                taskMode = input.taskMode,
                targetCount = input.targetCount,
                selectedAssigneeIds = if (assignee == null && input.assignmentMode == RecurringAssignmentMode.EACH_MEMBER) selectedIds else emptyList()
            )
            val proposed = draft.withCurrentManager(members)
            // Đồng thời kiểm tra kết quả sau sửa: không biến người đang sửa thành người nhận bị hạn chế.
            if (!proposed.canBeManagedBy(freshActor, members)) {
                return@withTransaction RecurringResult.INVALID_ASSIGNEE
            }
            dao.upsert(skipTodayIfAlreadyPastDue(proposed))
            if (editingId == null) {
                dao.insertCreationRequest(
                    RecurringCreationRequest(creationRequestId, freshActor.id, freshActor.familyId, proposed.id)
                )
            }
            RecurringResult.SAVED
        }
        // Sinh nhiệm vụ và gửi thông báo sau khi transaction lưu lịch đã hoàn tất.
        if (result == RecurringResult.SAVED || result == RecurringResult.ALREADY_CREATED) generateAfterSave()
        return result
    }

    suspend fun setActive(actor: User, scheduleId: String, active: Boolean): RecurringResult {
        val result = database.withTransaction {
            val freshActor = freshManager(actor) ?: return@withTransaction RecurringResult.NOT_ALLOWED
            val stored = dao.getById(scheduleId)
            if (stored == null || stored.familyId != freshActor.familyId) {
                return@withTransaction RecurringResult.NOT_FOUND
            }
            val members = database.userDao().getUsersByFamilySync(freshActor.familyId)
            val schedule = stored.withCurrentManager(members)
            if (!schedule.canBeManagedBy(freshActor, members)) return@withTransaction RecurringResult.INVALID_ASSIGNEE

            if (active && schedule.hasMissingDedicatedRecipient(members)) return@withTransaction RecurringResult.INVALID_ASSIGNEE
            if (active && schedule.isFlexibleWeekly && schedule.targetCount > schedule.maximumWeeklyRounds()) {
                return@withTransaction RecurringResult.INVALID_CONFIGURATION
            }
            val updated = schedule.copy(isActive = active)
            dao.upsert(if (active) skipTodayIfAlreadyPastDue(updated) else updated)
            if (active) RecurringResult.RESUMED else RecurringResult.PAUSED
        }
        if (result == RecurringResult.RESUMED) generateAfterSave()
        return result
    }

    /** Xóa lịch trình. Các nhiệm vụ đã sinh trước đó vẫn được giữ lại. */
    suspend fun deleteSchedule(actor: User, scheduleId: String): RecurringResult =
        database.withTransaction {
            val freshActor = freshManager(actor) ?: return@withTransaction RecurringResult.NOT_ALLOWED
            val stored = dao.getById(scheduleId)
            if (stored == null || stored.familyId != freshActor.familyId) {
                return@withTransaction RecurringResult.NOT_FOUND
            }
            val members = database.userDao().getUsersByFamilySync(freshActor.familyId)
            val schedule = stored.withCurrentManager(members)
            if (!schedule.canBeManagedBy(freshActor, members)) return@withTransaction RecurringResult.INVALID_ASSIGNEE

            dao.deleteById(scheduleId)
            RecurringResult.DELETED
        }

    /** Chỉ gọi trong transaction quản lý lịch; phiên trên UI có thể đã cũ. */
    private suspend fun freshManager(actor: User): User? {
        val freshActor = database.userDao().getUserByIdSync(actor.id) ?: return null
        return freshActor.takeIf {
            it.role == UserRole.ADMIN && it.familyId.isNotBlank() &&
                it.familyId == actor.familyId && dao.countFamily(it.familyId) > 0
        }
    }

    /** Lưu lịch đã thành công; lỗi DB khi sinh việc sẽ được thử lại ở lần chạy sau. */
    private suspend fun generateAfterSave() {
        try {
            generateDueTasks()
        } catch (exception: SQLiteException) {
            // Không bắt CancellationException: coroutine vẫn hủy bình thường.
            Log.w("RecurringScheduleRepo", "Schedule saved; task generation deferred", exception)
        }
    }

    /**
     * Tạo mới / sửa / bật lại lịch trình SAU giờ hạn của hôm nay -> không sinh việc hôm nay
     * (tránh vừa tạo xong đã có một nhiệm vụ quá hạn). Lần đầu sẽ là kỳ kế tiếp.
     */
    private fun skipTodayIfAlreadyPastDue(schedule: RecurringSchedule): RecurringSchedule {
        // Sửa lịch đang tạm dừng không đánh dấu thêm kỳ; khi bật lại mới xử lý hạn của hôm nay.
        if (!schedule.isActive) return schedule
        val currentClock = clock
        val zone = currentClock.zone
        val now = currentClock.millis()
        val today = RecurringSchedule.dateOf(now, zone)
        val occurrence = schedule.occurrenceDateFor(today)
        val todayEpoch = occurrence.toEpochDay()
        val alreadyPast = ((schedule.isFlexibleWeekly || schedule.occursOn(today)) &&
                schedule.dueAtMillis(occurrence, zone) <= now) || !hasEnoughDays(schedule, now, zone)
        return if (alreadyPast && schedule.lastGeneratedEpochDay < todayEpoch) {
            schedule.copy(lastGeneratedEpochDay = todayEpoch)
        } else {
            schedule
        }
    }

    private fun hasEnoughDays(schedule: RecurringSchedule, now: Long, zone: ZoneId): Boolean =
        !schedule.isFlexibleWeekly || schedule.usableWorkDays(now, zone) >= schedule.targetCount

    // ─────────────────────────── Sinh nhiệm vụ tự động ───────────────────────────

    /**
     * Mỗi lần sinh lưu nhiệm vụ, thông báo trong app và dấu đã sinh trong cùng transaction.
     * Nếu lưu thông báo lỗi thì rollback cả nhiệm vụ để lần chạy sau có thể thử lại.
     * Thông báo hệ thống chỉ phát sau khi commit; gọi lại không tạo trùng nhiệm vụ/hộp thư.
     */
    suspend fun generateDueTasks(): Int = generateMutex.withLock {
        val generationClock = clock
        val zone = generationClock.zone
        val now = generationClock.millis()
        val today = RecurringSchedule.dateOf(now, zone)
        val createdTasks = mutableListOf<GenerationResult>()

        dao.getActiveSchedules().forEach { candidate ->
            val created = database.withTransaction {
                val stored = dao.getById(candidate.id) ?: return@withTransaction emptyList<GenerationResult>()
                val members = database.userDao().getUsersByFamilySync(stored.familyId)
                val schedule = stored.withCurrentManager(members)
                // Sửa lịch mồ côi trước cả kiểm tra kỳ đã sinh, giữ nguyên marker và các Task cũ.
                if (schedule != stored) dao.upsert(schedule)
                if (!schedule.isActive) return@withTransaction emptyList()
                if (schedule.hasMissingDedicatedRecipient(members) ||
                    (schedule.isFlexibleWeekly && schedule.targetCount > schedule.maximumWeeklyRounds())) {
                    dao.upsert(schedule.copy(isActive = false))
                    return@withTransaction emptyList()
                }
                val occurrence = schedule.occurrenceDateFor(today)
                val occurrenceEpoch = occurrence.toEpochDay()
                if (schedule.lastGeneratedEpochDay >= occurrenceEpoch) return@withTransaction emptyList()
                if (!schedule.isFlexibleWeekly && !schedule.occursOn(today)) return@withTransaction emptyList()
                if (schedule.isFlexibleWeekly && (schedule.dueAtMillis(occurrence, zone) <= now || !hasEnoughDays(schedule, now, zone))) {
                    dao.markGenerated(schedule.id, occurrenceEpoch)
                    return@withTransaction emptyList()
                }

                if (dao.countFamily(schedule.familyId) == 0) {
                    dao.upsert(schedule.copy(isActive = false))
                    return@withTransaction emptyList()
                }

                // Chốt danh sách người nhận mới nhất trong cùng transaction với cả bộ nhiệm vụ.
                // Cả nhà: mỗi kỳ lấy lại thành viên; không giao cho người tạo hoặc người không có người duyệt.
                val generated = schedule.tasksForOccurrence(occurrence, members, now, zone).mapNotNull { task ->
                    if (dao.insertTaskIfAbsent(task) == -1L) null
                    else GenerationResult(persistAssigneeNotifications(schedule, task))
                }
                // Kể cả không có người hợp lệ hoặc các ID đã tồn tại, kỳ này vẫn đã được xử lý.
                // Đổi chế độ/sửa lịch sau đó chỉ ảnh hưởng kỳ chưa sinh, không thêm lại bộ việc hôm nay.
                dao.markGenerated(schedule.id, occurrenceEpoch)
                generated
            }
            createdTasks += created
        }

        createdTasks.mapNotNull { it.notification }.forEach { notification ->
            deliverCommittedSystemNotification(
                post = { systemPushSender(notification.title, notification.message) },
                onExpectedFailure = { error ->
                    Log.w("RecurringScheduleRepo", "Inbox saved; system notification unavailable", error)
                },
                onUnexpectedFailure = { error ->
                    Log.e("RecurringScheduleRepo", "Inbox saved; unexpected system notification failure", error)
                }
            )
        }
        createdTasks.size
    }

    private data class TaskNotification(val title: String, val message: String)
    private data class GenerationResult(val notification: TaskNotification?)

    /** Chỉ gọi trong transaction sinh nhiệm vụ, trước khi đánh dấu đã sinh. */
    private suspend fun persistAssigneeNotifications(schedule: RecurringSchedule, task: Task): TaskNotification? {
        val receivers = if (task.assignedToUserId.isNotBlank()) {
            listOf(task.assignedToUserId)
        } else {
            dao.getUserIdsInFamily(schedule.familyId).filter { it != task.createdByUserId }
        }
        if (receivers.isEmpty()) return null

        val res = ServiceLocale.localizedContext(context)
        val assignee = task.assignedToUserName.ifBlank { res.getString(R.string.rec_everyone) }
        val notification = TaskNotification(
            title = res.getString(if (task.isFlexibleWeekly) R.string.rec_noti_flexible_title else R.string.rec_noti_title),
            message = if (task.isFlexibleWeekly) res.getString(
                R.string.rec_noti_flexible_message, task.title, task.targetCount,
                java.time.format.DateTimeFormatter.ofPattern("HH:mm dd/MM", ServiceLocale.currentLocale(context))
                    .withZone(zone()).format(java.time.Instant.ofEpochMilli(task.deadlineTimestamp)), assignee, task.points
            ) else res.getString(
                R.string.rec_noti_message,
                task.title,
                RecurringSchedule.formatMinuteOfDay(schedule.dueMinuteOfDay),
                assignee,
                task.points
            )
        )
        database.notificationDao().insertNotifications(
            receivers.map { userId ->
                NotificationItem(
                    id = UUID.randomUUID().toString(),
                    userId = userId,
                    title = notification.title,
                    message = notification.message,
                    timestamp = nowMillis()
                )
            }
        )
        return notification
    }

}
