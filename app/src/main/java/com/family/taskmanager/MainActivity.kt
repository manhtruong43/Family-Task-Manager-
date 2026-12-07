package com.family.taskmanager

import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.family.taskmanager.ui.auth.LoginScreen
import com.family.taskmanager.ui.auth.LoginViewModel
import com.family.taskmanager.ui.calendar.CalendarScreen
import com.family.taskmanager.ui.family.FamilySetupScreen
import com.family.taskmanager.ui.family.FamilyViewModel
import com.family.taskmanager.ui.home.HomeScreen
import com.family.taskmanager.ui.home.HomeViewModel
import com.family.taskmanager.ui.navigation.Screen
import com.family.taskmanager.ui.rewards.RewardsScreen
import com.family.taskmanager.ui.rewards.RewardsViewModel
import com.family.taskmanager.ui.settings.SettingsScreen
import com.family.taskmanager.ui.statistics.StatisticsScreen
import com.family.taskmanager.ui.task.CreateEditTaskScreen
import com.family.taskmanager.ui.task.TaskDetailScreen
import com.family.taskmanager.ui.theme.FamilyTaskManagerTheme
import com.family.taskmanager.ui.theme.findActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        // Giữ gesture bar trong suốt nhưng bật scrim tương phản cho thanh điều hướng 3 nút (API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = true
        }
        setContent {
            FamilyTaskManagerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF1E1B4B)
                ) {
                    FamilyTaskManagerApp()
                }
            }
        }
    }
}

@Composable
fun FamilyTaskManagerApp() {
    val navController = rememberNavController()
    // Điều phối tập trung màu icon thanh hệ thống theo metadata của Screen và độ sáng nền Material
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val systemBarAppearance = resolveSystemBarAppearance(
        route = currentBackStackEntry?.destination?.route,
        statusBarSurfaceLuminance = MaterialTheme.colorScheme.surface.luminance(),
        navigationBarSurfaceLuminance = MaterialTheme.colorScheme.background.luminance()
    )
    SystemBarAppearanceEffect(appearance = systemBarAppearance)

    // Lưu userId qua rememberSaveable để không bị mất khi xoay màn hình (orientation change)
    var loggedInUserId by rememberSaveable { mutableStateOf<String?>(null) }
    
    // Sử dụng instance HomeViewModel chung để quản lý trạng thái phiên đăng nhập nhất quán
    val homeViewModel: HomeViewModel = hiltViewModel()
    val currentUser by homeViewModel.currentUser.collectAsState()

    // Đồng bộ userId vào ViewModel khi khởi tạo hoặc sau khi xoay màn hình
    LaunchedEffect(loggedInUserId) {
        if (loggedInUserId != null) {
            homeViewModel.setCurrentUserId(loggedInUserId)
        }
    }

    NavHost(
        navController = navController,
        startDestination = Screen.Login.route
    ) {
        composable(Screen.Login.route) {
            val loginViewModel: LoginViewModel = hiltViewModel()
            LoginScreen(
                viewModel = loginViewModel,
                onLoginSuccess = { user ->
                    loggedInUserId = user.id
                    homeViewModel.setCurrentUser(user)
                    if (user.familyId.isEmpty()) {
                        navController.navigate(Screen.FamilySetup.route) {
                            popUpTo(Screen.Login.route) { inclusive = true }
                        }
                    } else {
                        navController.navigate(Screen.Home.route) {
                            popUpTo(Screen.Login.route) { inclusive = true }
                        }
                    }
                }
            )
        }

        composable(Screen.FamilySetup.route) {
            val familyViewModel: FamilyViewModel = hiltViewModel()
            val user = currentUser
            if (user != null) {
                FamilySetupScreen(
                    currentUser = user,
                    viewModel = familyViewModel,
                    onSuccess = { _ ->
                        navController.navigate(Screen.Home.route) {
                            popUpTo(Screen.FamilySetup.route) { inclusive = true }
                        }
                    }
                )
            }
        }

        composable(Screen.Home.route) {
            HomeScreen(
                viewModel = homeViewModel,
                onCreateTaskClick = { navController.navigate(Screen.CreateTask.createRoute()) },
                onTaskClick = { taskId -> navController.navigate(Screen.TaskDetail.createRoute(taskId)) },
                onRewardsClick = { navController.navigate(Screen.Rewards.route) },
                onCalendarClick = { navController.navigate(Screen.Calendar.route) },
                onStatisticsClick = { navController.navigate(Screen.Statistics.route) },
                onSettingsClick = { navController.navigate(Screen.Settings.route) }
            )
        }

        composable(
            route = Screen.CreateTask.route,
            arguments = listOf(navArgument("mode") {
                type = NavType.StringType
                defaultValue = "ONE_TIME"
            })
        ) { backStackEntry ->
            val initialMode = backStackEntry.arguments?.getString("mode") ?: "ONE_TIME"
            CreateEditTaskScreen(
                viewModel = homeViewModel,
                initialCreationMode = initialMode,
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Screen.EditTask.route,
            arguments = listOf(navArgument("taskId") { type = NavType.StringType })
        ) { backStackEntry ->
            CreateEditTaskScreen(
                viewModel = homeViewModel,
                taskId = backStackEntry.arguments?.getString("taskId"),
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Screen.TaskDetail.route,
            arguments = listOf(navArgument("taskId") { type = NavType.StringType })
        ) { backStackEntry ->
            val taskId = backStackEntry.arguments?.getString("taskId") ?: ""

            TaskDetailScreen(
                taskId = taskId,
                viewModel = homeViewModel,
                onBack = { navController.popBackStack() },
                onEditClick = { id -> navController.navigate(Screen.EditTask.createRoute(id)) }
            )
        }

        composable(Screen.Rewards.route) {
            val rewardsViewModel: RewardsViewModel = hiltViewModel()
            LaunchedEffect(rewardsViewModel, currentUser?.id) {
                currentUser?.let { rewardsViewModel.setCurrentUser(it) }
            }

            RewardsScreen(
                viewModel = rewardsViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Screen.Calendar.route) {
            CalendarScreen(
                viewModel = homeViewModel,
                onBack = { navController.popBackStack() },
                onTaskClick = { taskId -> navController.navigate(Screen.TaskDetail.createRoute(taskId)) },
                onCreateRecurringClick = { navController.navigate(Screen.CreateTask.createRoute("RECURRING")) }
            )
        }

        composable(Screen.Statistics.route) {
            StatisticsScreen(
                viewModel = homeViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Screen.Settings.route) {
            SettingsScreen(
                viewModel = homeViewModel,
                onBack = { navController.popBackStack() },
                onLogout = {
                    loggedInUserId = null
                    homeViewModel.setCurrentUserId(null)
                    navController.navigate(Screen.Login.route) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }
    }
}

internal data class SystemBarAppearance(
    val lightStatusBars: Boolean,
    val lightNavigationBars: Boolean
)

internal fun resolveSystemBarAppearance(
    route: String?,
    statusBarSurfaceLuminance: Float,
    navigationBarSurfaceLuminance: Float
): SystemBarAppearance {
    val usesMaterialSurface = Screen.fromRoute(route)?.usesMaterialSurface == true
    return SystemBarAppearance(
        lightStatusBars = usesMaterialSurface && statusBarSurfaceLuminance > 0.5f,
        lightNavigationBars = usesMaterialSurface && navigationBarSurfaceLuminance > 0.5f
    )
}

/**
 * Dùng DisposableEffect theo khóa (view, appearance): chạy đồng bộ ngay lúc commit (không trễ
 * frame như LaunchedEffect) và không chạy thừa khi các state không liên quan như currentUser thay đổi.
 */
@Composable
internal fun SystemBarAppearanceEffect(appearance: SystemBarAppearance) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(view, appearance) {
            view.context.findActivity()?.window?.let { window ->
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = appearance.lightStatusBars
                controller.isAppearanceLightNavigationBars = appearance.lightNavigationBars
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = if (appearance.lightNavigationBars) {
                        0xE6FFFFFF.toInt()
                    } else {
                        0x801B1B1B.toInt()
                    }
                }
            }
            onDispose { }
        }
    }
}
