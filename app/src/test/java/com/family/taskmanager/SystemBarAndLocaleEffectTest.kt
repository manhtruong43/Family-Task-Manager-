package com.family.taskmanager

import android.app.Application
import android.view.View
import android.view.ViewParent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.family.taskmanager.ui.navigation.Screen
import com.family.taskmanager.ui.task.GlassPhotoViewerOverlay
import com.family.taskmanager.ui.theme.AppLanguage
import com.family.taskmanager.ui.theme.CollectWithLatestContext
import com.family.taskmanager.ui.theme.DarkDialogSystemBarsEffect
import com.family.taskmanager.ui.theme.FamilyTaskManagerTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Kiểm thử:
 * - Đồng bộ màu icon thanh hệ thống theo metadata [Screen.usesMaterialSurface]/theme và tránh trôi
 *   giữa danh sách lớp con [Screen] với [Screen.fromRoute].
 * - Giữ icon thanh hệ thống sáng trên [ModalBottomSheet] nền tối bằng [DarkDialogSystemBarsEffect].
 * - Helper production [CollectWithLatestContext] (dùng bởi Settings/Rewards/Calendar) đọc đúng
 *   chuỗi ngôn ngữ mới sau khi đổi ngôn ngữ trực tiếp mà không tạo lại Activity.
 * - [GlassPhotoViewerOverlay]: clamp index ngoài biên, điều hướng trước/sau, chạm ảnh không tự đóng,
 *   xóa focus bàn phím khi mở, và đóng bằng nút Đóng / nút Back hệ thống.
 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "vi-h891dp")
@LooperMode(LooperMode.Mode.PAUSED)
class SystemBarAndLocaleEffectTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun resetToVietnamese() {
        AppLanguage.setLanguage(compose.activity, AppLanguage.VIETNAMESE)
    }

    @After
    fun restoreVietnamese() {
        AppLanguage.setLanguage(compose.activity, AppLanguage.VIETNAMESE)
    }

    @Test
    fun allScreenSubclasses_roundTripUniquelyThroughFromRoute_andUnknownFallsBackToDarkBars() {
        val declaredSubclasses = Screen::class.java.declaredClasses
            .filter { Screen::class.java.isAssignableFrom(it) && it != Screen::class.java }
        assertEquals(declaredSubclasses.size, Screen.all.size)
        assertEquals(Screen.all.size, Screen.all.map { it.route }.toSet().size)

        Screen.all.forEach { screen ->
            assertTrue(screen.route.isNotBlank())
            assertEquals(screen, Screen.fromRoute(screen.route))
        }

        assertNull(Screen.fromRoute(null))
        assertNull(Screen.fromRoute("unknown_route"))
        assertEquals(
            SystemBarAppearance(lightStatusBars = false, lightNavigationBars = false),
            resolveSystemBarAppearance(
                route = null,
                statusBarSurfaceLuminance = 1f,
                navigationBarSurfaceLuminance = 1f
            )
        )
        assertEquals(
            SystemBarAppearance(lightStatusBars = false, lightNavigationBars = false),
            resolveSystemBarAppearance(
                route = "unknown_route",
                statusBarSurfaceLuminance = 1f,
                navigationBarSurfaceLuminance = 1f
            )
        )
    }

    @Test
    fun systemBarsToggleByScreenMetadataAndTheme_andIgnoreUnrelatedRecompositions() {
        assertTrue(Screen.CreateTask.usesMaterialSurface)
        assertTrue(Screen.EditTask.usesMaterialSurface)
        assertFalse(Screen.Home.usesMaterialSurface)
        assertFalse(Screen.TaskDetail.usesMaterialSurface)

        val currentRoute = mutableStateOf(Screen.Home.route)
        val darkTheme = mutableStateOf(value = false)
        val unrelatedTick = mutableIntStateOf(0)

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                FamilyTaskManagerTheme(darkTheme = darkTheme.value, dynamicColor = false) {
                    // Đọc biến không liên quan để kích hoạt recompose trong cùng scope
                    unrelatedTick.intValue
                    val appearance = resolveSystemBarAppearance(
                        route = currentRoute.value,
                        statusBarSurfaceLuminance = MaterialTheme.colorScheme.surface.luminance(),
                        navigationBarSurfaceLuminance = MaterialTheme.colorScheme.background.luminance(),
                    )
                    SystemBarAppearanceEffect(appearance = appearance)
                }
            }
        }
        compose.waitForIdle()

        val controller = WindowCompat.getInsetsController(
            compose.activity.window,
            compose.activity.window.decorView
        )
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)
        @Suppress("DEPRECATION")
        assertEquals(0x801B1B1B.toInt(), compose.activity.window.navigationBarColor)

        // Mở màn CreateTask trên nền sáng -> icon thanh hệ thống phải chuyển sang tối (light bars = true)
        compose.runOnIdle { currentRoute.value = Screen.CreateTask.route }
        compose.waitForIdle()
        assertTrue(controller.isAppearanceLightStatusBars)
        assertTrue(controller.isAppearanceLightNavigationBars)
        @Suppress("DEPRECATION")
        assertEquals(0xE6FFFFFF.toInt(), compose.activity.window.navigationBarColor)

        // Nếu overlay/dialog tạm đổi cờ và có recompose không liên quan -> DisposableEffect có khóa không ghi đè lại
        compose.runOnIdle {
            controller.isAppearanceLightStatusBars = false
            unrelatedTick.intValue++
        }
        compose.waitForIdle()
        assertFalse(controller.isAppearanceLightStatusBars)

        // Chuyển sang Dark Mode trên màn EditTask -> icon lại là màu sáng (light bars = false)
        compose.runOnIdle {
            currentRoute.value = Screen.EditTask.route
            darkTheme.value = true
        }
        compose.waitForIdle()
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)
        @Suppress("DEPRECATION")
        assertEquals(0x801B1B1B.toInt(), compose.activity.window.navigationBarColor)

        // Quay lại Light Mode trên EditTask rồi thoát về Home -> về lại icon sáng trên nền tối
        compose.runOnIdle { darkTheme.value = false }
        compose.waitForIdle()
        assertTrue(controller.isAppearanceLightStatusBars)
        assertTrue(controller.isAppearanceLightNavigationBars)

        compose.runOnIdle { currentRoute.value = Screen.Home.route }
        compose.waitForIdle()
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)
        @Suppress("DEPRECATION")
        assertEquals(0x801B1B1B.toInt(), compose.activity.window.navigationBarColor)
    }

    @Test
    fun darkModalBottomSheet_keepsLightIconsOnDarkSheetInLightTheme() {
        var sheetWindow: Window? = null

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                FamilyTaskManagerTheme(darkTheme = false, dynamicColor = false) {
                    ModalBottomSheet(
                        onDismissRequest = {},
                        containerColor = Color(0xFF1E1B4B),
                        contentColor = Color.White
                    ) {
                        DarkDialogSystemBarsEffect()
                        sheetWindow = LocalView.current.parent.findDialogWindowForTest()
                        Text("Dark sheet")
                    }
                }
            }
        }
        compose.waitForIdle()

        val window = sheetWindow
        assertNotNull(window)
        val controller = WindowCompat.getInsetsController(window!!, window.decorView)
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)
    }

    @Test
    fun collectWithLatestContextResolvesNewLocale_afterRuntimeLanguageSwitch() {
        val messages = MutableSharedFlow<Int>(extraBufferCapacity = 4)
        val emittedTexts = mutableListOf<String>()

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                FamilyTaskManagerTheme(dynamicColor = false) {
                    CollectWithLatestContext(flow = messages) { latestContext, resId ->
                        emittedTexts.add(latestContext.getString(resId))
                    }
                }
            }
        }
        compose.waitForIdle()

        compose.runOnIdle { messages.tryEmit(R.string.set_msg_name_saved) }
        compose.waitForIdle()

        compose.runOnIdle { AppLanguage.setLanguage(compose.activity, AppLanguage.ENGLISH) }
        compose.waitForIdle()

        compose.runOnIdle { messages.tryEmit(R.string.set_msg_name_saved) }
        compose.waitForIdle()

        compose.runOnIdle { AppLanguage.setLanguage(compose.activity, AppLanguage.VIETNAMESE) }
        compose.waitForIdle()

        compose.runOnIdle { messages.tryEmit(R.string.set_msg_name_saved) }
        compose.waitForIdle()

        assertEquals(
            listOf(
                "Đã lưu tên mới",
                "Name saved",
                "Đã lưu tên mới"
            ),
            emittedTexts
        )
    }

    @Test
    fun glassPhotoViewerOverlay_clampsIndex_navigates_blocksImageTap_clearsFocus_andDismisses() {
        val images = listOf("file:///a.jpg", "file:///b.jpg", "file:///c.jpg")
        val viewerOpen = mutableStateOf(false)
        val initialIndex = mutableIntStateOf(99)
        var textFieldFocused = false
        var keyboardHideCount = 0
        var dismissCount = 0
        val fakeKeyboardController = object : SoftwareKeyboardController {
            override fun show() = Unit
            override fun hide() {
                keyboardHideCount++
            }
        }

        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                FamilyTaskManagerTheme(dynamicColor = false) {
                    CompositionLocalProvider(LocalSoftwareKeyboardController provides fakeKeyboardController) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            val note = remember { mutableStateOf("") }
                            OutlinedTextField(
                                value = note.value,
                                onValueChange = { note.value = it },
                                modifier = Modifier
                                    .testTag("proof_note")
                                    .onFocusChanged { textFieldFocused = it.isFocused }
                            )
                            if (viewerOpen.value) {
                                GlassPhotoViewerOverlay(
                                    imageUrls = images,
                                    initialIndex = initialIndex.intValue,
                                    onDismiss = {
                                        dismissCount++
                                        viewerOpen.value = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()

        // Chạm vào ô nhập ghi chú (chế độ touch như người dùng thật) -> focus bật lên
        compose.onNodeWithTag("proof_note").performClick()
        compose.waitForIdle()
        assertTrue(textFieldFocused)

        // initialIndex = 99 vượt biên -> clamp về "3 / 3", đồng thời xóa focus và ẩn bàn phím
        compose.runOnIdle { viewerOpen.value = true }
        compose.waitForIdle()
        assertFalse(textFieldFocused)
        assertEquals(1, keyboardHideCount)
        compose.onNodeWithText("3 / 3").assertIsDisplayed()

        // Chạm trực tiếp vào ảnh không được đóng overlay
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.cd_zoomed_image))
            .performClick()
        compose.waitForIdle()
        assertTrue(viewerOpen.value)
        assertEquals(0, dismissCount)

        // Điều hướng về ảnh trước rồi tiến lại ảnh sau
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.cd_prev_image))
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 / 3").assertIsDisplayed()

        compose.onNodeWithContentDescription(compose.activity.getString(R.string.cd_next_image))
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithText("3 / 3").assertIsDisplayed()

        // Đóng bằng nút Đóng
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.cd_close))
            .performClick()
        compose.waitForIdle()
        assertFalse(viewerOpen.value)
        assertEquals(1, dismissCount)

        // Mở lại với initialIndex âm (-5) -> clamp về "1 / 3", sau đó đóng bằng nút Back hệ thống
        compose.runOnIdle {
            initialIndex.intValue = -5
            viewerOpen.value = true
        }
        compose.waitForIdle()
        compose.onNodeWithText("1 / 3").assertIsDisplayed()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertFalse(viewerOpen.value)
        assertEquals(2, dismissCount)
    }
}

private tailrec fun ViewParent?.findDialogWindowForTest(): Window? = when (this) {
    is DialogWindowProvider -> window
    is View -> parent.findDialogWindowForTest()
    else -> null
}
