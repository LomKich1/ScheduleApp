package com.schedule.app.ui.navigation

sealed class Screen(val route: String) {
    object Files    : Screen("files")
    object Bells    : Screen("bells")
    object Settings : Screen("settings")
    object DebugSettings : Screen("debug_settings")
}
