package com.family.taskmanager.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** Kiểu lặp lại của lịch trình cố định. */
enum class RepeatType {
    DAILY,   // Hằng ngày
    WEEKLY   // Hằng tuần vào các thứ được chọn
}

/** Cách giao cho Cả nhà trong mỗi kỳ; giao đích danh vẫn chỉ sinh một việc riêng. */
enum class RecurringAssignmentMode {
    SHARED,      // Một việc chung, người hợp lệ nhận trước sẽ làm
    EACH_MEMBER  // Mỗi thành viên hợp lệ một việc riêng
}

/**
 * Lịch trình cố định (Chức năng 6 - Lập kế hoạch: tạo lịch trình hằng ngày/tuần cố định).
 *
 * Mỗi lịch trình là một "mẫu" nhiệm vụ. Vào mỗi ngày đến lịch, ứng dụng tự sinh
 * một việc chung hoặc các việc riêng từ mẫu này (xem RecurringScheduleRepository.generateDueTasks),
 * nên nhiệm vụ sinh ra đi qua đúng luồng sẵn có: làm -> nộp minh chứng -> duyệt -> cộng điểm.
 */
@Entity(tableName = "recurring_schedules")
data class RecurringSchedule(
    @PrimaryKey val id: String,
    val familyId: String,
    val title: String,
    val description: String = "",
    /** Rỗng = giao cho cả nhà (giống Task). */
    val assignedToUserId: String = "",
    val assignedToUserName: String = "",
    val priority: TaskPriority = TaskPriority.MEDIUM,
    val points: Int = 10,
    val repeatType: RepeatType = RepeatType.DAILY,
    /** Bit 0 = Thứ Hai ... bit 6 = Chủ Nhật. Chỉ dùng khi repeatType = WEEKLY. */
    val daysOfWeekMask: Int = 0,
    /** Giờ hết hạn trong ngày, tính bằng phút kể từ 00:00 (vd 20:00 = 1200). */
    val dueMinuteOfDay: Int = DEFAULT_DUE_MINUTE,
    val isActive: Boolean = true,
    /** Người giao/quản lý hiện tại; chuyển khi rời nhóm, không đổi các Task đã sinh. */
    val createdByUserId: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** Ngày gần nhất đã sinh nhiệm vụ (LocalDate.toEpochDay theo giờ máy). -1 = chưa sinh lần nào. */
    val lastGeneratedEpochDay: Long = -1L,
    /** Chỉ áp dụng khi assignedToUserId rỗng. Lịch cũ giữ chế độ một việc chung. */
    @ColumnInfo(defaultValue = "'SHARED'")
    val assignmentMode: RecurringAssignmentMode = RecurringAssignmentMode.SHARED,
    /** Dữ liệu cũ DB 9; scheduler dùng cấu hình chung từ NotificationPreferences thay cho giá trị này. */
    @ColumnInfo(defaultValue = "30")
    val reminderLeadMinutes: Int = Task.DEFAULT_REMINDER_LEAD_MINUTES,
    @ColumnInfo(defaultValue = "'FIXED'")
    val taskMode: TaskMode = TaskMode.FIXED,
    @ColumnInfo(defaultValue = "1")
    val targetCount: Int = 1,
    /** Rỗng = lấy mọi người hợp lệ; có giá trị = chỉ những người đã chọn. */
    @ColumnInfo(defaultValue = "''")
    val selectedAssigneeIds: List<String> = emptyList()
) {
    /** Lịch trình có rơi vào ngày [date] không (không xét bật/tắt). */
    val isFlexibleWeekly: Boolean get() = taskMode == TaskMode.FLEXIBLE_WEEKLY

    /** Một kỳ linh hoạt luôn là tuần Thứ Hai–Chủ Nhật, kể cả mở app giữa tuần. */
    fun occurrenceDateFor(date: LocalDate): LocalDate =
        if (isFlexibleWeekly) date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) else date

    fun occursOn(date: LocalDate): Boolean = if (isFlexibleWeekly) date.dayOfWeek == DayOfWeek.MONDAY else when (repeatType) {
        RepeatType.DAILY -> true
        RepeatType.WEEKLY -> isDaySelected(daysOfWeekMask, date.dayOfWeek.value - 1)
    }

    /** Thời điểm hết hạn (epoch millis) của lần lặp vào ngày [date]. */
    fun dueAtMillis(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long =
        (if (isFlexibleWeekly) occurrenceDateFor(date).plusDays(6) else date)
            .atTime(dueMinuteOfDay.coerceIn(0, 1439) / 60, dueMinuteOfDay.coerceIn(0, 1439) % 60)
            // Gap: dịch giờ địa phương tới trước theo độ dài gap. Overlap: chọn offset sớm hơn.
            .atZone(zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()

    /** Đếm ngày địa phương thực sự có khoảng thời gian trước hạn, không tính ngày chỉ chạm 00:00. */
    fun usableWorkDays(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Int =
        FlexibleWorkDates.countAvailable(nowMillis, dueAtMillis(dateOf(nowMillis, zone), zone), zone)

    fun maximumWeeklyRounds(): Int = maximumWeeklyRounds(dueMinuteOfDay)

    /** Id cố định cho nhiệm vụ sinh ra vào ngày [date] -> không bao giờ sinh trùng 2 lần. */
    fun taskIdFor(date: LocalDate): String = "rec_${id}_${occurrenceDateFor(date).toEpochDay()}"

    /**
     * Dựng nhiệm vụ cho một kỳ từ danh sách thành viên mới nhất.
     * Không mang trạng thái/người đã nhận/minh chứng của kỳ trước sang.
     * Repository gọi trong transaction để cố định thành viên, lưu cả bộ và đánh dấu kỳ nguyên tử.
     */
    fun tasksForOccurrence(
        date: LocalDate,
        members: List<User>,
        generatedAt: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<Task> {
        val effective = withCurrentManager(members)
        if (!effective.hasSafeManager(members) || effective.shouldAutoPauseFlexible(members)) return emptyList()
        val assignees = effective.recipientsForOccurrence(members)
        val separateForEveryone = effective.assignedToUserId.isEmpty() &&
            effective.assignmentMode == RecurringAssignmentMode.EACH_MEMBER
        return assignees.map { assignee ->
            Task(
                id = if (separateForEveryone) "${taskIdFor(date)}_each_${assignee!!.id}" else taskIdFor(date),
                title = title,
                description = description,
                familyId = familyId,
                assignedToUserId = assignee?.id.orEmpty(),
                assignedToUserName = assignee?.name.orEmpty(),
                createdByUserId = effective.createdByUserId,
                priority = priority,
                status = TaskStatus.TODO,
                points = points,
                deadlineTimestamp = dueAtMillis(date, zone),
                createdAt = generatedAt,
                openToAll = assignee == null,
                reminderLeadMinutes = reminderLeadMinutes,
                taskMode = taskMode,
                targetCount = if (isFlexibleWeekly) targetCount else 1
            )
        }
    }

    /**
     * Cùng quy tắc quản lý ở UI và repository. Repository phải truyền actor/thành viên mới nhất
     * trong transaction. Người tạo vẫn quản lý được lịch; lịch chung nhận trước giữ hành vi cũ.
     */
    fun canBeManagedBy(actor: User?, members: List<User>): Boolean {
        if (actor == null || actor.role != UserRole.ADMIN ||
            actor.familyId.isBlank() || actor.familyId != familyId
        ) return false
        val effective = withCurrentManager(members)
        if (!effective.hasSafeManager(members)) return false
        if (effective.assignedToUserId == actor.id) return false
        if (actor.id == effective.createdByUserId) return true
        return effective.assignedToUserId.isNotEmpty() ||
            effective.assignmentMode != RecurringAssignmentMode.EACH_MEMBER ||
            effective.recipientsForOccurrence(members).none { it?.id == actor.id }
    }

    /**
     * Khôi phục lịch mất người quản lý từ thành viên hiện tại, cùng quy tắc cho UI và DB.
     * Giữ người quản lý hợp lệ đã có; chọn theo ID ổn định khi cần chuyển, không chọn người nhận đích danh.
     * Repository lưu bản sửa trong transaction; bản tính này không tác động các Task đã sinh.
     */
    fun withCurrentManager(members: List<User>): RecurringSchedule {
        val candidates = managerCandidates(members)
        val managerId = when {
            candidates.any { it.id == createdByUserId } -> createdByUserId
            candidates.isNotEmpty() -> candidates.first().id
            else -> null
        }
        val nextAssignmentMode = if (assignedToUserId.isNotEmpty()) RecurringAssignmentMode.SHARED else assignmentMode
        val nextSelectedIds = if (assignedToUserId.isEmpty() && nextAssignmentMode == RecurringAssignmentMode.EACH_MEMBER) {
            selectedAssigneeIds
        } else emptyList()
        val needsFieldCleanup = nextAssignmentMode != assignmentMode || nextSelectedIds != selectedAssigneeIds
        if (managerId != null) {
            if (!isFlexibleWeekly && hasMissingDedicatedRecipient(members)) {
                return asSharedWithManager(managerId)
            }
            val nextActive = isActive && !shouldAutoPauseFlexible(members)
            return when {
                needsFieldCleanup -> copy(
                    createdByUserId = managerId,
                    isActive = nextActive,
                    assignmentMode = nextAssignmentMode,
                    selectedAssigneeIds = nextSelectedIds
                )
                managerId == createdByUserId && nextActive == isActive -> this
                else -> copy(createdByUserId = managerId, isActive = nextActive)
            }
        }
        val admins = if (familyId.isBlank()) emptyList()
            else members.filter { it.familyId == familyId && it.role == UserRole.ADMIN }.distinctBy { it.id }
        // Giữ tương thích lịch cố định cũ. Lịch linh hoạt không được tự mở rộng tập người nhận.
        return if (!isFlexibleWeekly && assignedToUserId.isNotEmpty() && admins.size == 1) {
            asSharedWithManager(admins.single().id)
        } else if (needsFieldCleanup) {
            copy(
                isActive = false,
                assignmentMode = nextAssignmentMode,
                selectedAssigneeIds = nextSelectedIds
            )
        } else if (isActive) copy(isActive = false) else this
    }

    /** Chuẩn hóa trạng thái hiển thị khi danh sách thành viên cùng gia đình đã tải. */
    fun displayForMembers(members: List<User>): RecurringSchedule =
        if (familyId.isNotBlank() && members.any { it.familyId == familyId }) withCurrentManager(members) else this

    private fun asSharedWithManager(managerId: String): RecurringSchedule = copy(
        createdByUserId = managerId,
        assignedToUserId = "",
        assignedToUserName = "",
        assignmentMode = RecurringAssignmentMode.SHARED,
        selectedAssigneeIds = emptyList()
    )

    private fun managerCandidates(members: List<User>): List<User> = if (familyId.isBlank()) emptyList() else members
        .filter { it.familyId == familyId && it.role == UserRole.ADMIN && it.id != assignedToUserId }
        .filter { assignedToUserId.isNotEmpty() || assignmentMode != RecurringAssignmentMode.EACH_MEMBER ||
            selectedAssigneeIds.isEmpty() || it.id !in selectedAssigneeIds }
        .distinctBy { it.id }.sortedBy { it.id }

    fun hasSafeManager(members: List<User>): Boolean = managerCandidates(members).any { it.id == createdByUserId }

    /** Chỉ mở form khôi phục. Repository vẫn bắt buộc kết quả lưu có quản lý không nhận việc. */
    fun canRecoverManagerBy(actor: User?, members: List<User>): Boolean {
        if (actor == null || actor.role != UserRole.ADMIN || actor.familyId != familyId || familyId.isBlank()) return false
        if (members.none { it.id == actor.id && it.familyId == familyId && it.role == UserRole.ADMIN }) return false
        val effective = withCurrentManager(members)
        return !effective.isActive && !effective.hasSafeManager(members)
    }

    fun canEditBy(actor: User?, members: List<User>): Boolean =
        canBeManagedBy(actor, members) || canRecoverManagerBy(actor, members)

    fun hasMissingDedicatedRecipient(members: List<User>): Boolean =
        assignedToUserId.isNotEmpty() &&
            (familyId.isBlank() || members.none { it.id == assignedToUserId && it.familyId == familyId })

    fun hasInvalidFlexibleConfiguration(): Boolean =
        isFlexibleWeekly && (
            targetCount !in Task.MIN_FLEXIBLE_TARGET_COUNT..maximumWeeklyRounds() ||
                (assignedToUserId.isEmpty() && assignmentMode != RecurringAssignmentMode.EACH_MEMBER)
            )

    fun shouldAutoPauseFlexible(members: List<User>): Boolean =
        isFlexibleWeekly && (hasMissingDedicatedRecipient(members) || hasInvalidFlexibleConfiguration())

    private fun recipientsForOccurrence(members: List<User>): List<User?> {
        if (familyId.isBlank()) return emptyList()
        val familyMembers = members.filter { it.familyId == familyId }.distinctBy { it.id }
        fun hasReviewer(worker: User): Boolean = familyMembers.any {
            it.role == UserRole.ADMIN && it.id != worker.id
        }
        return when {
            assignedToUserId.isNotEmpty() -> listOfNotNull(
                familyMembers.firstOrNull { it.id == assignedToUserId && hasReviewer(it) }
            )
            assignmentMode == RecurringAssignmentMode.EACH_MEMBER -> familyMembers.filter {
                it.id != createdByUserId && hasReviewer(it) &&
                    (selectedAssigneeIds.isEmpty() || it.id in selectedAssigneeIds)
            }
            else -> if (isFlexibleWeekly) emptyList() else listOf(null)
        }
    }

    /**
     * Lịch tuần đã chọn đủ 7 ngày thì coi như hằng ngày (dùng khi hiển thị).
     * Viết dạng hàm (không phải thuộc tính) để Room không hiểu nhầm là một cột.
     */
    fun repeatsEveryDay(): Boolean =
        repeatType == RepeatType.DAILY || (daysOfWeekMask and ALL_DAYS_MASK) == ALL_DAYS_MASK

    companion object {
        const val DEFAULT_DUE_MINUTE = 20 * 60
        const val ALL_DAYS_MASK = 0b111_1111
        const val MAX_POINTS = 1_000
        const val MAX_TITLE_LENGTH = 60
        const val MAX_DESCRIPTION_LENGTH = 150

        /** [dayIndex]: 0 = Thứ Hai ... 6 = Chủ Nhật. */
        fun isDaySelected(mask: Int, dayIndex: Int): Boolean = (mask and (1 shl dayIndex)) != 0

        fun toggleDay(mask: Int, dayIndex: Int): Int = mask xor (1 shl dayIndex)

        fun dateOf(millis: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
            Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

        fun formatMinuteOfDay(minuteOfDay: Int): String {
            val clamped = minuteOfDay.coerceIn(0, 1439)
            return "%02d:%02d".format(Locale.US, clamped / 60, clamped % 60)
        }

        fun maximumWeeklyRounds(dueMinuteOfDay: Int): Int =
            if (dueMinuteOfDay.coerceIn(0, 1439) == 0) 6 else Task.MAX_FLEXIBLE_TARGET_COUNT
    }
}

/** Định dạng Room thuần Java, giữ nguyên ID kể cả khi có dấu phân cách. */
class RecurringRecipientIdsConverter {
    @TypeConverter
    fun encode(ids: List<String>): String = ids.joinToString("&") {
        java.net.URLEncoder.encode(it, "UTF-8")
    }

    @TypeConverter
    fun decode(value: String): List<String> = if (value.isEmpty()) emptyList() else
        value.split("&").map { java.net.URLDecoder.decode(it, "UTF-8") }
}
