package com.family.taskmanager.ui.theme

import android.view.View
import android.view.ViewParent
import android.view.Window
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/**
 * Inset nội dung cho Scaffold khi bật edge-to-edge: kết hợp thanh hệ thống và vùng tai thỏ/đục lỗ
 * (displayCutout), tách riêng IME để không cộng trùng với .imePadding() trên màn hình có form.
 */
@Composable
fun screenContentWindowInsets(): WindowInsets =
    WindowInsets.systemBars.union(WindowInsets.displayCutout)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun topAppBarWindowInsets(): WindowInsets =
    TopAppBarDefaults.windowInsets.union(
        WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
    )

@Composable
fun navigationBarWindowInsets(): WindowInsets =
    NavigationBarDefaults.windowInsets.union(
        WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
    )

/**
 * Inset cạnh End cho FloatingActionButton (Material 3 Scaffold không tự trừ inset ngang cho FAB),
 * tránh nút nổi đè lên camera đục lỗ hoặc thanh điều hướng 3 nút khi xoay ngang mà không làm phình
 * bề rộng FAB bởi inset cạnh Start.
 */
@Composable
fun fabEndWindowInsets(): WindowInsets =
    WindowInsets.navigationBars
        .union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.End)

/**
 * Inset vùng an toàn phía trên (status bar + displayCutout) đặt TRƯỚC `.verticalScroll(...)`
 * cho màn hình form không có TopAppBar để nội dung cuộn không trôi đè lên icon thanh trạng thái.
 */
@Composable
fun topSafeAreaWindowInsets(): WindowInsets =
    WindowInsets.statusBars
        .union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Top)

/**
 * Inset an toàn đáy + ngang đặt SAU `.verticalScroll(...)` cho các màn hình form có `.imePadding()`
 * phía trước: giúp nội dung cuộn mượt sau thanh điều hướng và trừ [WindowInsets.ime] để không
 * cộng đúp khoảng đệm phía trên bàn phím khi IME mở.
 */
@Composable
fun scrollableFormInsets(): WindowInsets =
    WindowInsets.navigationBars
        .union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
        .exclude(WindowInsets.ime)

/**
 * Giữ icon thanh trạng thái và thanh điều hướng màu sáng trên cửa sổ Dialog / ModalBottomSheet nền
 * tối (tránh Material 3 mặc định đổi icon sang màu tối khi thiết bị ở Light Mode).
 */
@Composable
fun DarkDialogSystemBarsEffect() {
    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(view) {
            view.parent.findDialogWindow()?.let { dialogWindow ->
                val controller = WindowCompat.getInsetsController(dialogWindow, view)
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
            }
            onDispose { }
        }
    }
}

private tailrec fun ViewParent?.findDialogWindow(): Window? = when (this) {
    is DialogWindowProvider -> window
    is View -> parent.findDialogWindow()
    else -> null
}
