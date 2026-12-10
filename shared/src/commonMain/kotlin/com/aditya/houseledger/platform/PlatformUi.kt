package com.aditya.houseledger.platform

import androidx.compose.ui.graphics.Color

interface PlatformUi {
    /** True when the system "remove animations" setting is on. */
    val reducedMotion: Boolean

    /** Wallpaper-derived accent for the light theme, or null where unsupported. */
    fun dynamicLightAccent(): Color?
}
