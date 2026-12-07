package com.family.taskmanager.ui.navigation

sealed class Screen(
    val route: String,
    val usesMaterialSurface: Boolean = false
) {
    object Login : Screen("login")
    object FamilySetup : Screen("family_setup")
    object Home : Screen("home")
    object CreateTask : Screen("create_task?mode={mode}", usesMaterialSurface = true) {
        fun createRoute(mode: String = "ONE_TIME") = "create_task?mode=$mode"
    }
    object EditTask : Screen("edit_task/{taskId}", usesMaterialSurface = true) {
        fun createRoute(taskId: String) = "edit_task/$taskId"
    }
    object TaskDetail : Screen("task_detail/{taskId}") {
        fun createRoute(taskId: String) = "task_detail/$taskId"
    }
    object Rewards : Screen("rewards")
    object Calendar : Screen("calendar")
    object Statistics : Screen("statistics")
    object Settings : Screen("settings")

    companion object {
        // Dùng by lazy để tránh vòng lặp khởi tạo tĩnh sealed class <-> companion object
        val all: List<Screen> by lazy {
            listOf(
                Login,
                FamilySetup,
                Home,
                CreateTask,
                EditTask,
                TaskDetail,
                Rewards,
                Calendar,
                Statistics,
                Settings
            )
        }

        private val byRoute: Map<String, Screen> by lazy {
            all.associateBy { it.route }
        }

        fun fromRoute(route: String?): Screen? = route?.let(byRoute::get)
    }
}
