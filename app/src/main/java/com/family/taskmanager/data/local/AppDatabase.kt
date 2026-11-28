package com.family.taskmanager.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.family.taskmanager.data.model.RecurringRecipientIdsConverter
import com.family.taskmanager.data.model.DeadlineReminderReceipt
import com.family.taskmanager.data.model.FamilyGroup
import com.family.taskmanager.data.model.NotificationItem
import com.family.taskmanager.data.model.RecurringSchedule
import com.family.taskmanager.data.model.RecurringCreationRequest
import com.family.taskmanager.data.model.Reward
import com.family.taskmanager.data.model.RewardRedemption
import com.family.taskmanager.data.model.Task
import com.family.taskmanager.data.model.TaskApproval
import com.family.taskmanager.data.model.TaskSubmission
import com.family.taskmanager.data.model.TaskReaction
import com.family.taskmanager.data.model.User

@TypeConverters(RecurringRecipientIdsConverter::class)
@Database(
    entities = [
        User::class,
        FamilyGroup::class,
        Task::class,
        Reward::class,
        RewardRedemption::class,
        NotificationItem::class,
        TaskReaction::class,
        RecurringSchedule::class, // Lịch trình cố định (Chức năng 6 - Dũng)
        RecurringCreationRequest::class,
        TaskApproval::class,
        TaskSubmission::class,
        DeadlineReminderReceipt::class
    ],
    version = 13, // 12->13: từng lượt minh chứng linh hoạt được lưu và duyệt độc lập
    // Xuất schema ra app/schemas/ (cấu hình trong app/build.gradle.kts) để viết và kiểm tra migration
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun familyDao(): FamilyDao
    abstract fun taskDao(): TaskDao
    abstract fun rewardDao(): RewardDao
    abstract fun notificationDao(): NotificationDao
    abstract fun deadlineReminderDao(): DeadlineReminderDao
    abstract fun taskApprovalDao(): TaskApprovalDao
    abstract fun taskSubmissionDao(): TaskSubmissionDao
    abstract fun taskReactionDao(): TaskReactionDao
    abstract fun recurringScheduleDao(): RecurringScheduleDao
}
