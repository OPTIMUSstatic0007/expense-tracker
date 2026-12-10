package com.aditya.houseledger.platform

import androidx.compose.runtime.compositionLocalOf

/** Light physical feedback. [tick] is for pad keys and small selections; [confirm] is for save and delete. */
interface Haptics {
    fun tick()
    fun confirm()
}

/** Does nothing: the default where a device has no haptics, and in tests. */
object NoHaptics : Haptics {
    override fun tick() = Unit
    override fun confirm() = Unit
}

val LocalHaptics = compositionLocalOf<Haptics> { NoHaptics }
