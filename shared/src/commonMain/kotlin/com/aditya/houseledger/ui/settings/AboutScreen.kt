package com.aditya.houseledger.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.ui.APP_NAME
import com.aditya.houseledger.update.UpdateCheck
import com.aditya.houseledger.update.UpdateOutcome
import kotlinx.coroutines.launch

/** Opens [url] in the browser; false when this phone has nothing to open it with. */
fun UriHandler.tryOpen(url: String): Boolean = try {
    openUri(url)
    true
} catch (_: IllegalArgumentException) {
    false
}

/** About: the version, a check for a newer one, and the licences. */
@Composable
fun AboutScreen(updates: UpdateCheck?, version: String, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showLicence by remember { mutableStateOf(false) }
    fun open(url: String) { if (!uri.tryOpen(url)) message = "No browser found. The address is $url" }

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("$APP_NAME $version", Modifier.testTag("about-version"), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        if (updates != null) {
            val latest by updates.latest.collectAsState()
            latest?.let { info ->
                Button({ open(info.apkUrl) }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("about-download")) { Text("Download version ${info.version}") }
            }
            OutlinedButton(
                {
                    busy = true
                    message = null
                    scope.launch {
                        message = when (updates.refresh(force = true)) {
                            UpdateOutcome.NEWER -> "Version ${updates.latest.value?.version} is available."
                            UpdateOutcome.UP_TO_DATE -> "You have the latest version."
                            else -> "Couldn't check for updates. Try again later."
                        }
                        busy = false
                    }
                },
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("about-check"), enabled = !busy,
            ) { Text(if (busy) "Checking…" else "Check for updates") }
        }
        message?.let {
            Text(
                it, Modifier.testTag("about-message").semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground,
            )
        }
        OutlinedButton({ open(UpdateCheck.RELEASES_URL) }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("about-releases")) { Text("All versions on GitHub") }

        Text("Licences", Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        Text("The text is set in Inter, under the SIL Open Font License 1.1.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
        OutlinedButton({ showLicence = !showLicence }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("about-licence")) {
            Text(if (showLicence) "Hide the licence" else "Read the licence")
        }
        if (showLicence) Text(INTER_LICENCE, Modifier.testTag("about-licence-text"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
