package com.skatingcoach.android.ui

import android.app.ActivityManager
import android.app.UiModeManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// The time slider keeps its original colors in both themes.
internal object Rink {
    val board = Color(0xFF0C3152)
    val ice = Color(0xFF85E6FF)
}

@Composable
internal fun solidRink(): Boolean {
    val context = LocalContext.current
    return context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true ||
        (Build.VERSION.SDK_INT >= 34 && (context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f) > 0f)
}
