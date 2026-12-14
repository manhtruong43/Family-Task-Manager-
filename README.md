# 🏠 Family Task Manager

<div align="center">

![Android](https://img.shields.io/badge/Platform-Android-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0.0-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-2025.01.00-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)
![Room](https://img.shields.io/badge/Room-2.6.1-0288D1?style=for-the-badge&logo=databricks&logoColor=white)
![Hilt](https://img.shields.io/badge/Hilt-2.51.1-FF6F00?style=for-the-badge&logo=dagger&logoColor=white)

**Ứng dụng quản lý nhiệm vụ gia đình thông minh — phân công, theo dõi, thưởng điểm và tạo động lực cho mọi thành viên.**

_Dự án nhóm môn Phát triển Ứng dụng Di động — Học viện Công nghệ Bưu chính Viễn thông (PTIT)_

</div>

---

## 📋 Mục lục

- [Giới thiệu](#-giới-thiệu)
- [Tính năng chính](#-tính-năng-chính)
- [Luồng sử dụng](#-luồng-sử-dụng-user-flow)
- [Kiến trúc hệ thống](#-kiến-trúc-hệ-thống)
- [Cơ sở dữ liệu](#-thiết-kế-cơ-sở-dữ-liệu)
- [Công nghệ sử dụng](#-công-nghệ-sử-dụng)
- [Cài đặt & Chạy thử](#-cài-đặt--chạy-thử)
- [Cấu trúc dự án](#-cấu-trúc-dự-án)
- [Phân công thành viên](#-phân-công-thành-viên)
- [Ảnh chụp màn hình](#-ảnh-chụp-màn-hình)

---

## 🌟 Giới thiệu

**Family Task Manager** là ứng dụng Android giúp các gia đình:
- **Phân chia** công việc nhà một cách công bằng, minh bạch
- **Theo dõi** tiến độ thực hiện theo thời gian thực
- **Tạo động lực** thông qua hệ thống tích điểm & đổi thưởng
- **Gắn kết** các thành viên qua tính năng react, thống kê bảng xếp hạng

---

## ✨ Tính năng chính

| # | Tính năng | Mô tả |
|---|-----------|-------|
| 1 | 👥 **Nhóm gia đình** | Tạo nhóm với mã mời 6 chữ số; Admin/Member phân quyền tự động, cô lập dữ liệu theo `familyId` |
| 2 | 📋 **Phân chia công việc hợp nhất** | Tạo việc **Một lần**, **Lặp lại cố định** hoặc **Linh hoạt trong tuần (đủ N lần)** ngay tại Trang chủ; giao 1 người, cả nhà hoặc mỗi người 1 việc; chọn ngày/giờ hạn chót, ưu tiên, điểm thưởng |
| 3 | 🔄 **Theo dõi tiến độ & Nộp theo ngày** | 5 trạng thái (`TODO` → `IN_PROGRESS` → `PENDING_APPROVAL` → `COMPLETED` / `REJECTED`); việc linh hoạt hỗ trợ nộp minh chứng độc lập từng ngày và duyệt từng lượt (`TaskSubmission`, `TaskApproval`) |
| 4 | 📸 **Xác nhận bằng ảnh** | Nộp 1–6 ảnh minh chứng lưu bền vững trong bộ nhớ riêng (`ProofImageStorage`); phóng to toàn màn hình; tự dọn ảnh rác sau commit |
| 5 | 🔔 **Nhắc nhở thông minh** | Push Notification khi giao việc, duyệt, từ chối, đổi thưởng; nhắc hạn chót linh hoạt **30 phút / 1 giờ / 2 giờ**, nhắc sớm đa mốc cho việc linh hoạt và tự khôi phục báo thức sau khởi động lại máy |
| 6 | ⭐ **Hệ thống điểm thưởng** | Tích điểm nguyên tử trong Room Transaction khi Admin duyệt; đổi phần thưởng gia đình, chặn trừ điểm âm |
| 7 | 📅 **Lịch kế hoạch & Lịch lặp** | Calendar tuần tương tác, xem dự kiến lịch lặp tương lai, khối việc linh hoạt trong tuần và quản lý lịch trình lặp ngày/tuần |
| 8 | 📊 **Thống kê năng suất** | Donut Chart, Bar Chart, Bảng xếp hạng theo lịch sử duyệt (`TaskApproval`), bộ lọc tuần/tháng/tất cả |
| 9 | 🌐 **Đa ngôn ngữ & Edge-to-Edge** | Tiếng Việt (mặc định) + Tiếng Anh đổi tức thì (đồng bộ cả Dialog & Notification); giao diện Glassmorphism tối ưu Edge-to-Edge |
| 10 | 😍 **Phản ứng cảm xúc** | React emoji (👍❤️🎉😄👏) trên mỗi nhiệm vụ |

---

## 🚶 Luồng sử dụng (User Flow)

```
┌─────────────────────────────────────────────────────────────┐
│  Bước 1: Đăng ký / Đăng nhập                                │
│  → Chọn vai trò (Admin - Bố/Mẹ | Member - Con)             │
│  → Chọn avatar emoji                                         │
└─────────────────────┬───────────────────────────────────────┘
                      │
        ┌─────────────▼─────────────┐
        │    Đã có gia đình?        │
        └──────┬────────────┬───────┘
               │ Không      │ Có
               ▼            ▼
    ┌──────────────┐  ┌────────────────┐
    │ Tạo nhóm GĐ │  │ Nhập mã mời    │
    │ → Sinh mã    │  │ → Tham gia ngay│
    │   mời 6 số   │  └────────────────┘
    └──────┬───────┘
           │
           ▼
┌──────────────────────────────────────────────────────────────┐
│  Màn hình chính (Home)                                       │
│  ┌─────────────────────────────────────────────────────────┐ │
│  │ Tab: Tất cả | Của tôi | Cần duyệt | Đã xong           │ │
│  │ Filter theo thành viên                                  │ │
│  │ Hiển thị điểm & avatar các thành viên                  │ │
│  └─────────────────────────────────────────────────────────┘ │
│  Navigation: 🏠Home | 📅Calendar | 📊Statistics | ⚙Settings │
└──────────────────────────────────────────────────────────────┘
           │
    ┌──────▼──────────────────────────────────┐
    │           Vòng đời nhiệm vụ              │
    │  Tạo → Giao → 📋 Chưa làm              │
    │               → ⏳ Đang làm             │
    │               → 📸 Chờ duyệt (có ảnh)  │
    │               → ✅ Hoàn thành (+điểm)  │
    │               → ❌ Từ chối (làm lại)   │
    └─────────────────────────────────────────┘
```

---

## 🏗 Kiến trúc hệ thống

Ứng dụng áp dụng kiến trúc **MVVM (Model-View-ViewModel)** kết hợp **Repository Pattern**:

```
┌─────────────────────────────────────────────────────┐
│                      UI Layer                        │
│   Compose Screens → ViewModels (StateFlow/LiveData) │
└──────────────────────────┬──────────────────────────┘
                           │ observe / collect
┌──────────────────────────▼──────────────────────────┐
│                    Domain Layer                      │
│              Repository (Business Logic)             │
└──────────────────────────┬──────────────────────────┘
                           │
┌──────────────────────────▼──────────────────────────┐
│                    Data Layer                        │
│         DAO (Room)  +  Services (Notification)      │
└──────────────────────────┬──────────────────────────┘
                           │
┌──────────────────────────▼──────────────────────────┐
│                  Database Layer                      │
│              Room SQLite (AppDatabase)               │
└─────────────────────────────────────────────────────┘
```

### Sơ đồ phụ thuộc (Dependency Graph)

```
Hilt DI Container
│
├── AppDatabase (v13, Room Migrations v4→v13) ────────────────┐
│   ├── UserDao                ├── NotificationDao            │
│   ├── FamilyDao              ├── DeadlineReminderDao        │
│   ├── TaskDao                ├── TaskApprovalDao            │
│   ├── TaskSubmissionDao      ├── TaskReactionDao            │
│   └── RewardDao              └── RecurringScheduleDao       │
│                                                             │
├── Services & Storage                                        │
│   ├── PushNotificationService + NotificationPreferences     │
│   ├── DeadlineReminderScheduler + DeadlineReminderStore     │
│   ├── EmailVerificationService (OTP)                        │
│   └── ProofImageStorage (filesDir/proof_images)             │
│                                                             │
├── Repositories                                              │
│   ├── UserRepository(UserDao)                               │
│   ├── FamilyRepository(FamilyDao, UserDao, RewardRepo)      │
│   ├── TaskRepository(DB, TaskDao, UserDao, NotifDao, ...)   │
│   ├── RecurringScheduleRepository(DB, NotifRepo)            │
│   ├── NotificationRepository(NotifDao, PushNotifService)    │
│   └── RewardRepository(RewardDao, UserDao, NotifDao, ...)   │
│
└── ViewModels
    ├── LoginViewModel(UserRepository, EmailVerification)
    ├── FamilyViewModel(FamilyRepository)
    ├── HomeViewModel(TaskRepo, UserRepo, FamilyRepo, ProofStorage)
    ├── RecurringScheduleViewModel(RecurringScheduleRepository)
    ├── RewardsViewModel(RewardRepository)
    └── SettingsViewModel(UserRepo, FamilyRepo, NotifPrefs)
```

---

## 🗄 Thiết kế Cơ sở dữ liệu (Room SQLite — Version 13)

Cơ sở dữ liệu gồm **12 bảng (Entities)**, **10 DAO** và chuỗi **Room Migrations `v4 ➔ v13`** (`AppMigrations.kt`, xuất schema JSON tại `app/schemas/`) để nâng cấp ứng dụng không mất dữ liệu cũ:

```sql
users (id, name, email, avatarUrl, role, familyId, points, isEmailVerified, relationLabel)
  │
  ├──► family_groups (id, name, inviteCode, adminId, createdAt)
  │
  ├──► tasks (id, title, description, familyId, assignedToUserId,
  │           assignedToUserName, createdByUserId, priority, status,
  │           points, deadlineTimestamp, proofImageUrl, proofNote, createdAt,
  │           openToAll, submissionRevision, taskMode, targetCount,
  │           completedCount, reminderLeadMinutes, assignmentGeneration)
  │      ├──► task_submissions (id, taskId, workDateEpochDay, workerId, ...)
  │      ├──► task_approvals (id, taskId, familyId, workerId, pointsAwarded, approvedAt, ...)
  │      ├──► task_reactions (id, taskId, userId, userName, emoji, timestamp)
  │      └──► deadline_reminder_receipts (taskId, deadline, stageKey, firedAt, ...)
  │
  ├──► recurring_schedules (id, familyId, title, assignedToUserId, priority, points,
  │                         repeatType, daysOfWeekMask, dueMinuteOfDay, isActive,
  │                         assignmentMode, reminderLeadMinutes, targetCount, recipientIds, ...)
  │      └──► recurring_creation_requests (requestId, actorId, familyId, scheduleId)
  │
  ├──► rewards (id, title, description, familyId, pointsRequired, iconName)
  │
  ├──► reward_redemptions (id, rewardId, rewardTitle, userId, userName,
  │                        familyId, pointsUsed, status, timestamp)
  │
  └──► notifications (id, userId, title, message, timestamp, isRead)
```

#### Enums

| Enum | Giá trị |
|------|---------|
| `UserRole` | `ADMIN`, `MEMBER` |
| `TaskStatus` | `TODO`, `IN_PROGRESS`, `PENDING_APPROVAL`, `COMPLETED`, `REJECTED` |
| `TaskMode` | `FIXED`, `FLEXIBLE_WEEKLY` |
| `TaskPriority` | `LOW`, `MEDIUM`, `HIGH` |
| `RepeatType` | `DAILY`, `WEEKLY` |
| `RecurringAssignmentMode` | `SHARED`, `EACH_MEMBER` |
| `RedemptionStatus` | `PENDING`, `APPROVED`, `REJECTED` |

---

## 🛠 Công nghệ sử dụng

| Công nghệ | Phiên bản | Mục đích |
|-----------|-----------|----------|
| **Kotlin** | 2.0.0 | Ngôn ngữ lập trình chính |
| **Jetpack Compose** | BOM 2025.01.00 | Xây dựng giao diện khai báo (Declarative UI) |
| **Material Design 3** | BOM 2025 | Hệ thống thiết kế giao diện |
| **Room Database** | 2.6.1 | Cơ sở dữ liệu SQLite cục bộ |
| **Hilt (Dagger)** | 2.51.1 | Dependency Injection |
| **Navigation Compose** | 2.8.5 | Điều hướng màn hình |
| **KSP** | 2.0.0-1.0.21 | Annotation Processing (thay kapt) |
| **Coroutines + Flow** | 1.9.0 | Lập trình bất đồng bộ & reactive |
| **Coil** | 2.7.0 | Tải và hiển thị hình ảnh |
| **Canvas API** | Compose | Vẽ biểu đồ tùy chỉnh (Donut Chart, Bar Chart) |
| **NotificationManager & AlarmManager** | Android | Push Notification local & báo thức nhắc hạn chót |
| **Robolectric + JUnit 4** | 4.16.1 / 4.13.2 | Kiểm thử tự động JVM & Room Migration |
| **Glassmorphism UI** | Custom | Thiết kế giao diện Glassmorphism + Edge-to-Edge Insets |

### Tại sao chọn những công nghệ này?

- **Room** thay vì Firebase: Đơn giản, không cần internet, phù hợp mạng LAN gia đình
- **Hilt** thay vì Koin: Tích hợp sâu với Android, compile-time safe
- **Compose** thay vì XML: Hiện đại, ít code hơn, UI reactive
- **KSP** thay vì KAPT: Nhanh hơn 2x khi build

---

## 🚀 Cài đặt & Chạy thử

### Yêu cầu

- Android Studio **Ladybug / Meerkat** hoặc mới hơn
- JDK **21** (JetBrains Runtime đi kèm Android Studio)
- Android SDK API Level **26+** (Android 8.0+)
- AGP **8.13.2** · Gradle **8.14.6**

### Bước 1: Clone dự án

```bash
git clone https://github.com/manhtruong43/Family-Task-Manager-.git
cd Family-Task-Manager-
```

### Bước 2: Mở bằng Android Studio

```
File → Open → Chọn thư mục dự án "Family-Task-Manager-"
```

### Bước 3: Sync Gradle

```
Android Studio tự động sync. Nếu không: File → Sync Project with Gradle Files
```

### Bước 4: Chạy ứng dụng

```
Run → Run 'app'  (hoặc Shift+F10)
```

> **Lưu ý:** Ứng dụng yêu cầu Android API 26+ (Android 8.0). Hãy đảm bảo máy ảo hoặc thiết bị thật đáp ứng yêu cầu.

### Build APK

```bash
./gradlew assembleDebug
# APK được tạo tại: app/build/outputs/apk/debug/app-debug.apk
```

---

## 📁 Cấu trúc dự án

```
app/src/main/java/com/family/taskmanager/
│
├── FamilyTaskApplication.kt       # @HiltAndroidApp - khởi tạo Hilt, scheduler
├── MainActivity.kt                # NavHost, điều hướng toàn cục & Edge-to-Edge
│
├── data/
│   ├── local/                     # Room DB v13, Migrations & 10 DAO
│   │   ├── AppDatabase.kt         # Room Database v13 (12 Entities, 10 DAOs)
│   │   ├── AppMigrations.kt       # Chuỗi Migration v4 → v13 bảo toàn dữ liệu
│   │   ├── UserDao.kt / FamilyDao.kt / TaskDao.kt
│   │   ├── TaskApprovalDao.kt / TaskSubmissionDao.kt / TaskReactionDao.kt
│   │   ├── RecurringScheduleDao.kt / RewardDao.kt
│   │   └── NotificationDao.kt / DeadlineReminderDao.kt
│   │
│   ├── model/                     # 12 Entities & Enums
│   │   ├── User.kt                # UserRole, relationLabel, displayRoleRes
│   │   ├── Task.kt                # TaskStatus, TaskPriority, TaskMode
│   │   ├── TaskApproval.kt / TaskSubmission.kt / FlexibleWorkDates.kt
│   │   ├── RecurringSchedule.kt / RecurringCreationRequest.kt
│   │   ├── FamilyGroup.kt / Reward.kt / NotificationItem.kt
│   │   ├── TaskReaction.kt / DeadlineReminderReceipt.kt
│   │
│   ├── repository/                # Business Logic Layer (Room Transactions)
│   │   ├── UserRepository.kt / FamilyRepository.kt
│   │   ├── TaskRepository.kt      # CRUD, duyệt 1/nhiều lượt, nộp theo ngày, push
│   │   ├── TaskPermissions.kt     # RBAC 2 lớp, chống tự duyệt & kẹt Admin
│   │   ├── ProofImageStorage.kt   # Lưu ảnh minh chứng nội bộ & dọn rác
│   │   ├── RecurringScheduleRepository.kt
│   │   ├── NotificationRepository.kt / RewardRepository.kt
│   │
│   └── service/                   # Android System Services & Scheduler
│       ├── PushNotificationService.kt / NotificationPreferences.kt
│       ├── DeadlineReminderScheduler.kt / DeadlineReminderPlan.kt
│       ├── DeadlineReminderStore.kt / ReminderAlarmJournal.kt
│       ├── DeadlineReminderReceiver.kt / BootReceiver.kt
│       ├── ServiceLocale.kt / EmailVerificationService.kt
│
├── di/
│   └── DatabaseModule.kt          # Hilt Module: DB v13 + Migrations, DAO, Services
│
└── ui/
    ├── auth/                      # LoginScreen.kt, LoginViewModel.kt
    ├── family/                    # FamilySetupScreen.kt, FamilyViewModel.kt
    ├── home/                      # HomeScreen.kt, HomeViewModel.kt, FamilyApprovalState.kt
    ├── task/
    │   ├── CreateEditTaskScreen.kt    # Hợp nhất 3 chế độ: Một lần / Lặp lại / Linh hoạt tuần
    │   ├── TaskDetailScreen.kt        # Vòng đời 5 trạng thái, nộp ảnh, duyệt từng lượt
    │   ├── FlexibleSubmissionList.kt  # Danh sách lượt nộp theo ngày của việc linh hoạt
    │   ├── TaskDeadlineSupport.kt     # Chọn ngày/giờ hạn chót & bảo toàn giây gốc
    │   └── UnifiedRecurringDraft.kt / UnifiedRecurringSaveSession.kt
    ├── rewards/                   # RewardsScreen.kt, RewardsViewModel.kt
    ├── calendar/                  # CalendarScreen.kt, RecurringScheduleSheet.kt, RecurringScheduleViewModel.kt
    ├── notifications/             # NotificationBell.kt
    ├── statistics/                # StatisticsScreen.kt, StatisticsData.kt, RollingStatisticsTime.kt
    ├── settings/                  # SettingsScreen.kt, SettingsViewModel.kt
    ├── navigation/                # Screen.kt (hỗ trợ route create_task?mode=...)
    └── theme/                     # AppLanguage.kt, WindowInsets.kt, Glassmorphism.kt, Color.kt, Theme.kt, Type.kt

app/src/main/res/
├── values/      (strings.xml, strings_task.xml, strings_services.xml, themes.xml)
└── values-en/   (strings.xml, strings_task.xml, strings_services.xml)
```

---

## 👥 Phân công thành viên

> **Chu trình kỹ thuật cá nhân (Chuẩn CDIO & PTIT):**  
> `Khảo sát & Đặc tả chức năng` ➔ `Thiết kế UI/UX (Figma)` ➔ `Hiện thực hóa UI (Jetpack Compose)` ➔ `Lập trình Logic & Dữ liệu (MVVM + Room)` ➔ `Bảo vệ dữ liệu & Quyền riêng tư` ➔ `Kiểm thử & Báo cáo kỹ thuật` ➔ `Thuyết trình & Vấn đáp bảo vệ`

### 📊 Bảng tổng quan phân bổ nhiệm vụ & Đối chiếu Chuẩn đầu ra (CLO)

| STT | Thành viên | Vai trò chính | Chức năng phụ trách (Mỗi người 3 CN) | Công việc chung nhóm | Tỷ lệ đóng góp |
|:---:|:---|:---|:---|:---|:---:|
| 1 | **Lỗ Mạnh Trường** | **Nhóm trưởng** (Architecture & Task Lead) | 1. Đăng ký / Đăng nhập & Xác thực<br>2. Phân chia & Giao nhiệm vụ<br>3. Theo dõi tiến độ & Duyệt việc kèm ảnh | Khởi tạo khung MVVM, cấu hình Hilt & Room, quản lý Git/GitHub, ghép mã nguồn | **40%** |
| 2 | **Phạm Nguyễn Dũng** | **Thành viên** (Services & Gamification Lead) | 4. Lập kế hoạch theo tuần/ngày<br>5. Hệ thống nhắc nhở (Push Notification)<br>6. Tích điểm & Phần thưởng gia đình | Tích hợp Android System Services, quản lý thông báo, xử lý bất đồng bộ Coroutines/Flow | **30%** |
| 3 | **Bùi Trung Kiên** | **Thành viên** (UI/UX Lead & Analytics) | 7. Thiết lập nhóm & Quản lý gia đình<br>8. Thống kê năng suất & Vẽ biểu đồ Canvas<br>9. Đa ngôn ngữ (i18n) & Hệ thống UI Glassmorphism | Thiết kế Design System, Master Layout, Glassmorphism tokens, điều hướng Navigation Compose | **30%** |

---

### 1. 👨‍💻 Lỗ Mạnh Trường — Nhóm trưởng (Team Leader)

- **Trách nhiệm chung:** Khởi tạo kiến trúc dự án tổng thể (Clean MVVM + Repository Pattern + Hilt DI + Room SQLite), thiết lập và quản lý luồng nhánh Git/GitHub, tổ chức họp nhóm, điều phối tiến độ, rà soát mã nguồn (Code Review) và tổng hợp báo cáo chung.
- **Tuân thủ Chuẩn đầu ra:**
  - **CLO1 (Phân tích & Thiết kế):** Phân tích đặc tả yêu cầu, thiết kế kiến trúc phân tầng (UI - Domain - Data Layer), thiết kế wireframe & Figma cho luồng Authentication và Task Management (>75% đạt chuẩn tối ưu).
  - **CLO2 (Xây dựng & Triển khai):** Hiện thực hóa giao diện bằng Jetpack Compose, lập trình ViewModel xử lý StateFlow phản ứng, xây dựng Entity/DAO cho Users & Tasks, tích hợp Hilt Injection.
  - **CLO3 (Báo cáo & Bảo vệ):** Viết báo cáo chuyên sâu các module phụ trách (>70% đề mục theo chuẩn), chuẩn bị slide tổng quan kiến trúc và trả lời vấn đáp mã nguồn trước hội đồng.

#### Danh mục chức năng & Tệp mã nguồn phụ trách:

| # | Chức năng chi tiết | Mô tả nghiệp vụ | Màn hình (UI) | File mã nguồn chính |
|---|-------------------|-----------------|---------------|---------------------|
| **1** | **Xác thực & Phân quyền tài khoản** | Đăng ký, đăng nhập tài khoản, chọn vai trò (`ADMIN` - Bố/Mẹ tách riêng `relationLabel` khỏi avatar / `MEMBER` - Con), chọn Avatar emoji, xác thực OTP email mô phỏng. | `LoginScreen` | `LoginViewModel.kt`<br>`UserRepository.kt`<br>`UserDao.kt`<br>`User.kt` |
| **2** | **Phân chia & Giao việc nhà hợp nhất** | Tạo việc **Một lần**, **Lặp lại cố định** hoặc **Linh hoạt trong tuần (đủ N lần)** ngay tại Trang chủ; giao 1 người / cả nhà / mỗi người 1 việc; chọn ngày/giờ hạn chót, ưu tiên, điểm thưởng. | `CreateEditTaskScreen` | `HomeViewModel.kt`<br>`Task.kt`, `TaskDeadlineSupport.kt`<br>`UnifiedRecurringDraft.kt` |
| **3** | **Vòng đời, Duyệt ảnh & Nộp từng ngày** | 5 trạng thái (`TODO` ➔ `IN_PROGRESS` ➔ `PENDING_APPROVAL` ➔ `COMPLETED` / `REJECTED`), lưu ảnh nội bộ (`ProofImageStorage`), chống duyệt nhầm `submissionRevision`, nộp từng ngày (`TaskSubmission`) & lịch sử duyệt (`TaskApproval`), thả emoji. | `HomeScreen`<br>`TaskDetailScreen` | `TaskRepository.kt`, `TaskPermissions.kt`<br>`TaskDao.kt`, `TaskSubmissionDao.kt`<br>`TaskApprovalDao.kt`, `TaskReactionDao.kt` |

* **Bảo vệ dữ liệu cá nhân & Quyền riêng tư:** Áp dụng RBAC 2 lớp + kiểm tra `freshActor` trong `database.withTransaction`; cấm Admin tự giao, tự sửa, tự hủy hoặc tự duyệt việc của chính mình; chặn Admin cuối cùng tự nhận việc chung hoặc rời nhóm khi còn việc dở (`ADMIN_MUST_STAY`).

---

### 2. 👨‍💻 Phạm Nguyễn Dũng — Thành viên (Services & Gamification Lead)

- **Trách nhiệm chung:** Nghiên cứu và tích hợp các dịch vụ nền tảng hệ điều hành Android (Android System Services, NotificationManager), cấu hình Notification Channel theo chuẩn Android 8.0+ (API 26+), lập lịch kiểm tra hạn chót, đồng bộ giao dịch điểm số giữa Task và Reward.
- **Tuân thủ Chuẩn đầu ra:**
  - **CLO1 (Phân tích & Thiết kế):** Phân tích mô hình Gamification khuyến khích thành viên làm việc nhà, thiết kế luồng chuyển trạng thái đổi thưởng và sơ đồ tương tác Lịch kế hoạch tuần/ngày trên Figma.
  - **CLO2 (Xây dựng & Triển khai):** Viết mã UI màn hình Calendar và Rewards bằng Jetpack Compose, lập trình Room Transaction trừ điểm an toàn khi đổi thưởng, tích hợp PushNotificationService phát thông báo hệ thống local mượt mà.
  - **CLO3 (Báo cáo & Bảo vệ):** Hoàn thiện báo cáo kỹ thuật cá nhân về cơ chế Notification và Transaction Data, slide thuyết trình luồng đổi thưởng và giải trình mã nguồn bất đồng bộ Coroutines.

#### Danh mục chức năng & Tệp mã nguồn phụ trách:

| # | Chức năng chi tiết | Mô tả nghiệp vụ | Màn hình (UI) | File mã nguồn chính |
|---|-------------------|-----------------|---------------|---------------------|
| **4** | **Lập kế hoạch & Lịch trình lặp lại** | Calendar tuần tương tác, dot indicator, dự kiến lịch lặp tương lai, khối việc linh hoạt trong tuần, tạo/sửa/bật-tắt lịch lặp ngày & tuần (kể cả việc linh hoạt lặp theo tuần) với biên nhận chống tạo trùng khi kill process. | `CalendarScreen`<br>`RecurringScheduleSheet` | `CalendarScreen.kt`<br>`RecurringScheduleRepository.kt`<br>`RecurringScheduleViewModel.kt` |
| **5** | **Hệ thống nhắc nhở thông minh** | Push Notification giao việc/duyệt/đổi quà; nhắc hạn linh hoạt **30 phút / 1 giờ / 2 giờ**, nhắc sớm đa mốc cho việc linh hoạt, gộp mốc trễ & khôi phục báo thức bền vững qua `BootReceiver`. | Hệ thống Notification Bar<br>`NotificationBell` | `DeadlineReminderScheduler.kt`<br>`DeadlineReminderStore.kt`<br>`PushNotificationService.kt`, `NotificationDao.kt` |
| **6** | **Tích điểm & Hệ sinh thái phần thưởng** | Cộng điểm nguyên tử khi duyệt việc, khởi tạo kho phần thưởng gia đình, thành viên gửi yêu cầu đổi quà bằng điểm tích lũy, Admin phê duyệt/từ chối hoàn điểm. | `RewardsScreen` | `RewardsViewModel.kt`<br>`RewardRepository.kt`<br>`RewardDao.kt`, `Reward.kt` |

* **Bảo vệ dữ liệu cá nhân & Quyền riêng tư:** Kiểm soát ràng buộc toàn vẹn dữ liệu điểm số (Validation không để điểm âm); bảo vệ quyền riêng tư nội dung thông báo; chỉ thành viên sở hữu mới thấy tiến trình đổi quà cá nhân.

---

### 3. 👨‍💻 Bùi Trung Kiên — Thành viên (UI/UX Lead & Analytics)

- **Trách nhiệm chung:** Phụ trách kiến trúc giao diện (Master Layout, TopAppBar, BottomNavigationBar, Glassmorphism Design System), chuẩn hóa bảng màu hiện đại, kiểu chữ (Typography) và các component tái sử dụng; thiết lập cơ chế đa ngôn ngữ (Localization) cho toàn bộ ứng dụng.
- **Tuân thủ Chuẩn đầu ra:**
  - **CLO1 (Phân tích & Thiết kế):** Xây dựng bộ Design System đồng nhất trên Figma (Màu sắc, Iconography, Glass Card, Layout mẫu), thiết kế wireframe cho màn hình Thống kê biểu đồ, Cài đặt và Nhóm gia đình.
  - **CLO2 (Xây dựng & Triển khai):** Lập trình vẽ biểu đồ nâng cao tùy chỉnh bằng Compose Canvas API (Donut Chart phân bổ % trạng thái, Bar Chart so sánh điểm), phát triển bộ theme Glassmorphism cao cấp, cấu hình hoàn chỉnh tài nguyên đa ngôn ngữ XML.
  - **CLO3 (Báo cáo & Bảo vệ):** Soạn thảo báo cáo kỹ thuật chi tiết phần UI/UX, thuật toán biểu đồ Canvas và quản lý nhóm gia đình; thuyết trình và trình chiếu trực quan sản phẩm khi bảo vệ.

#### Danh mục chức năng & Tệp mã nguồn phụ trách:

| # | Chức năng chi tiết | Mô tả nghiệp vụ | Màn hình (UI) | File mã nguồn chính |
|---|-------------------|-----------------|---------------|---------------------|
| **7** | **Thiết lập & Quản lý nhóm gia đình** | Tạo nhóm gia đình mới sinh mã mời 6 chữ số ngẫu nhiên, tham gia bằng mã mời, hỗ trợ cả Bố/Mẹ cùng quản lý nhóm, bảo vệ rời nhóm an toàn (`ADMIN_MUST_STAY`). | `FamilySetupScreen` | `FamilyViewModel.kt`<br>`FamilyRepository.kt`<br>`FamilyDao.kt`, `FamilyGroup.kt` |
| **8** | **Thống kê năng suất & Báo cáo** | Biểu đồ Donut Chart (tỷ lệ hoàn thành), Bar Chart (điểm tích lũy theo lịch sử duyệt `TaskApproval`), bảng xếp hạng gia đình & lọc theo tuần/tháng/tất cả. | `StatisticsScreen` | `StatisticsScreen.kt`<br>`StatisticsData.kt`<br>`RollingStatisticsTime.kt` |
| **9** | **Đa ngôn ngữ, Cài đặt & Edge-to-Edge** | Song ngữ Việt/Anh đổi tức thì đồng bộ cả Dialog/BottomSheet/Notification (`AppLanguage`), cài đặt nhắc trước 30p/1h/2h, hệ thống theme Glassmorphism & Edge-to-Edge (`WindowInsets`). | `SettingsScreen`<br>`Theme` & Components | `AppLanguage.kt`, `WindowInsets.kt`<br>`strings*.xml` (vi/en)<br>`Glassmorphism.kt`, `Theme.kt` |

* **Bảo vệ dữ liệu cá nhân & Quyền riêng tư:** Cô lập dữ liệu tuyệt đối giữa các gia đình bằng khóa ngoại `familyId`; mã mời gia đình được mã hóa và bảo mật; chỉ thành viên trong cùng nhóm mới xem được thống kê nội bộ gia đình.

---

### 📋 Ma trận phân công trách nhiệm (RACI Matrix)

| Module / Nhiệm vụ chính | Lỗ Mạnh Trường | Phạm Nguyễn Dũng | Bùi Trung Kiên |
|:---|:---:|:---:|:---:|
| **Khung dự án (Architecture & DI & Room)** | **R** (Responsible) / **A** (Accountable) | **C** (Consulted) | **C** (Consulted) |
| **Hệ thống Design UI & Glassmorphism** | **C** (Consulted) | **C** (Consulted) | **R** / **A** |
| **Module 1: Xác thực & Phân quyền (Auth)** | **R** / **A** | **I** (Informed) | **C** (Consulted) |
| **Module 2: Quản lý & Phân công Task** | **R** / **A** | **C** (Consulted) | **I** (Informed) |
| **Module 3: Vòng đời Task & Duyệt ảnh** | **R** / **A** | **C** (Consulted) | **I** (Informed) |
| **Module 4: Lịch tuần & Kế hoạch (Calendar)** | **I** (Informed) | **R** / **A** | **C** (Consulted) |
| **Module 5: Dịch vụ Push Notification** | **C** (Consulted) | **R** / **A** | **I** (Informed) |
| **Module 6: Gamification & Đổi phần thưởng** | **C** (Consulted) | **R** / **A** | **I** (Informed) |
| **Module 7: Nhóm gia đình & Mã mời** | **C** (Consulted) | **I** (Informed) | **R** / **A** |
| **Module 8: Thống kê & Biểu đồ Canvas** | **I** (Informed) | **C** (Consulted) | **R** / **A** |
| **Module 9: Đa ngôn ngữ (i18n) & Cài đặt** | **I** (Informed) | **I** (Informed) | **R** / **A** |
| **Kiểm thử tích hợp & Báo cáo tổng thể** | **R** / **A** | **R** | **R** |

> *Ghi chú RACI:* **R** = Thực hiện chính (Responsible), **A** = Chịu trách nhiệm duyệt (Accountable), **C** = Tham vấn hỗ trợ (Consulted), **I** = Nhận thông tin (Informed).

---

## 📸 Ảnh chụp màn hình

| Màn hình | Mô tả |
|----------|-------|
| 🔐 **Login** | Đăng ký tên, email, chọn vai trò (Admin/Member), chọn avatar emoji |
| 👨‍👩‍👦 **Family Setup** | Tạo nhóm + sinh mã mời 6 số; hoặc Nhập mã mời để tham gia |
| 🏠 **Home** | Tab lọc task, filter thành viên, FAB tạo việc, Bottom Navigation |
| ➕ **Create Task** | Form tạo việc: tiêu đề, mô tả, giao cho ai, ưu tiên, điểm, hạn chót |
| 📋 **Task Detail** | Xem chi tiết, cập nhật trạng thái, tải ảnh minh chứng, emoji reactions |
| 🎁 **Rewards** | Danh sách phần thưởng, đổi bằng điểm, duyệt yêu cầu (Admin) |
| 📅 **Calendar** | Lịch tuần tương tác, dot indicator số task, xem task theo ngày |
| 📊 **Statistics** | Donut Chart %, Bar Chart điểm, Bảng xếp hạng, Phân công công việc |
| ⚙️ **Settings** | Đổi avatar, sao chép mã mời, chuyển ngôn ngữ, Đăng xuất |

---

## 🔒 Bảo vệ dữ liệu & Phân quyền

| Quyền | ADMIN | MEMBER |
|-------|-------|--------|
| Tạo nhiệm vụ (Một lần / Lặp lại / Linh hoạt tuần) | ✅ | ❌ |
| Giao việc cho thành viên khác (không tự giao cho mình) | ✅ | ❌ |
| Sửa / Hủy / Duyệt / Từ chối việc của người khác (không tự duyệt việc của mình) | ✅ | ❌ |
| Tạo & duyệt phần thưởng | ✅ | ❌ |
| Cập nhật trạng thái & nộp ảnh minh chứng việc được giao | ✅ *(khi có Admin khác duyệt)* | ✅ |
| Xem danh sách gia đình, lịch & thống kê nội bộ | ✅ | ✅ |
| Đổi thưởng bằng điểm | ❌ | ✅ |

---

## 🧪 Kiểm thử

Dự án hiện có **37 bộ kiểm thử tự động** phủ toàn bộ phân quyền RBAC, Room Migrations (`v4 ➔ v13`), giao dịch cộng/trừ điểm, nộp minh chứng theo ngày, lịch lặp, khôi phục báo thức và đa ngôn ngữ:

| Loại Test | Framework | Số lượng & Trạng thái |
|-----------|-----------|------------|
| Unit Test & Robolectric (`app/src/test`) | JUnit 4 + Robolectric 4.16.1 | ✅ **32** file test (phân quyền, migration v6–v13, lịch lặp, nhắc hạn, thống kê, đa ngôn ngữ) |
| Integration Test (`app/src/androidTest`) | Room In-Memory DB + AndroidJUnit4 | ✅ **5** file test (`TaskRepositoryTest`, `FamilyRepositoryTest`, `RewardRepositoryTest`, `RecurringScheduleRepositoryTest`, `ProofImageStorageTest`) |

---

## 📄 Giấy phép

Dự án này được tạo phục vụ mục đích học tập trong khuôn khổ môn học **"Phát triển ứng dụng cho các thiết bị di động"** tại **Học viện Công nghệ Bưu chính Viễn thông (PTIT)**.

---

<div align="center">

Made with ❤️ by **Nhóm D23 — PTIT**  
**Lỗ Mạnh Trường • Phạm Nguyễn Dũng • Bùi Trung Kiên**

_"Gia đình gắn kết, việc nhà có tổ chức"_

</div>
