package com.aditya.houseledger.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import com.aditya.houseledger.android.debug.DebugActions
import com.aditya.houseledger.android.debug.DebugController
import com.aditya.houseledger.android.debug.DebugScreen
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {
    private val controller: DebugController by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val actions = DebugActions(
            signIn = { controller.signIn(this) },
            signOut = controller::signOut,
            syncNow = controller::syncNow,
            retrySetup = controller::retrySetup,
            addTestEntry = controller::addTestEntry,
            retryFailure = controller::retryFailure,
            importOrReimport = controller::importOrReimport,
            remap = controller::remap,
        )
        setContent {
            MaterialTheme {
                val state by controller.state.collectAsState()
                LaunchedEffect(Unit) { controller.refreshCloudCount() }
                DebugScreen(state, actions)
            }
        }
    }
}
