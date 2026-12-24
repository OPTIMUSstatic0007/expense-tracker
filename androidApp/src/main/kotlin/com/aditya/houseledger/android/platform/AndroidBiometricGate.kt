package com.aditya.houseledger.android.platform

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import com.aditya.houseledger.platform.BiometricGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.lang.ref.WeakReference
import kotlin.coroutines.resume

/** Fingerprint, face or the phone's own PIN, pattern or password: Android's own prompt from version 11, its screen-lock page before that. */
class AndroidBiometricGate(context: Context) : BiometricGate {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private var activity = WeakReference<ComponentActivity>(null)
    private var confirm: ActivityResultLauncher<Intent>? = null
    private var pending: CompletableDeferred<Boolean>? = null

    /** Call from the activity's onCreate; the registration ends with that activity. */
    fun attach(activity: ComponentActivity) {
        this.activity = WeakReference(activity)
        confirm = activity.activityResultRegistry.register("houseledger.unlock", activity, ActivityResultContracts.StartActivityForResult()) {
            pending?.complete(it.resultCode == Activity.RESULT_OK)
        }
    }

    override fun canAuthenticate(): Boolean = keyguard.isDeviceSecure

    override suspend fun authenticate(title: String): Boolean {
        // The screen lock was removed from the phone (which itself needs the PIN): nothing is left to check, and nobody is shut out.
        if (!canAuthenticate()) return true
        val host = activity.get() ?: return false
        return if (Build.VERSION.SDK_INT >= 30) prompt(host, title) else confirmCredential(title)
    }

    @RequiresApi(30)
    private suspend fun prompt(host: ComponentActivity, title: String): Boolean = suspendCancellableCoroutine { waiting ->
        val signal = CancellationSignal()
        waiting.invokeOnCancellation { signal.cancel() }
        BiometricPrompt.Builder(host).setTitle(title)
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL).build()
            .authenticate(signal, host.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { if (waiting.isActive) waiting.resume(true) }
                override fun onAuthenticationError(code: Int, message: CharSequence) { if (waiting.isActive) waiting.resume(false) }
            })
    }

    @Suppress("DEPRECATION")
    private suspend fun confirmCredential(title: String): Boolean {
        val intent = keyguard.createConfirmDeviceCredentialIntent(title, null) ?: return true
        val result = CompletableDeferred<Boolean>()
        pending = result
        return try {
            (confirm ?: return false).launch(intent)
            result.await()
        } finally {
            if (pending === result) pending = null
        }
    }
}
