package com.aditya.houseledger.ui.theme

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.runtime.compositionLocalOf

/** With reduced motion on, every animation is instant. */
class Motion(val reduced: Boolean) {
    fun <T> spec(normal: AnimationSpec<T>): AnimationSpec<T> = if (reduced) snap() else normal
}

val LocalMotion = compositionLocalOf { Motion(reduced = false) }
