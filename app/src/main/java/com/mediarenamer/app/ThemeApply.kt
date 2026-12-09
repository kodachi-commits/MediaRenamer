package com.mediarenamer.app

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsetsController

/** Theme helpers shared by the activities. Call [applyTheme] BEFORE super.onCreate. */
fun Activity.applyTheme(mode: ThemeMode): Boolean {
    val dark = mode.isDark(Appearance.systemNight(this))
    setTheme(Appearance.themeRes(dark))
    return dark
}

/** Dark icons on light bars and vice versa, so system bars stay legible in both themes. */
@Suppress("DEPRECATION")
fun Activity.applySystemBars(dark: Boolean) {
    if (Build.VERSION.SDK_INT >= 30) {
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
    } else {
        var f = window.decorView.systemUiVisibility
        f = if (dark) f and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() else f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= 26) f = if (dark) f and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv() else f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = f
    }
}
