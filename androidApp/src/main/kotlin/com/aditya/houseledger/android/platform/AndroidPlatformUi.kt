package com.aditya.houseledger.android.platform

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.graphics.Color
import com.aditya.houseledger.platform.PlatformUi

class AndroidPlatformUi(private val context: Context) : PlatformUi {
    // Read on each access so toggling "remove animations" applies without a restart.
    override val reducedMotion: Boolean
        get() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    override fun dynamicLightAccent(): Color? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val argb = context.getColor(android.R.color.system_accent1_600)
        return Color(argb)
    }
}
