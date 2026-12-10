package com.aditya.houseledger.android.platform

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import com.aditya.houseledger.platform.Haptics

/** Short vibrations for pad keys, save and delete. Silent when the system's touch feedback is switched off. */
class AndroidHaptics(private val context: Context) : Haptics {
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    // Read on each use so the system switch applies without a restart.
    private val enabled: Boolean
        get() = Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0

    override fun tick() = vibrate(EFFECT_TICK_ID, fallbackMs = 8)
    override fun confirm() = vibrate(EFFECT_CLICK_ID, fallbackMs = 18)

    private fun vibrate(predefined: Int, fallbackMs: Long) {
        val v = vibrator ?: return
        if (!enabled || !v.hasVibrator()) return
        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(predefined)
        } else {
            VibrationEffect.createOneShot(fallbackMs, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        v.vibrate(effect)
    }

    private companion object {
        const val EFFECT_TICK_ID = 2 // VibrationEffect.EFFECT_TICK
        const val EFFECT_CLICK_ID = 0 // VibrationEffect.EFFECT_CLICK
    }
}
