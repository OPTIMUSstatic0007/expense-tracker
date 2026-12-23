package com.aditya.houseledger.ui.manage

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.ui.components.Glyphs
import kotlinx.coroutines.CancellationException

/** Runs a write; returns null when it worked, the user's sentence for bad input, or [failure] for anything else. */
internal suspend fun manageWrite(failure: String, block: suspend () -> Unit): String? = try {
    block()
    null
} catch (e: CancellationException) {
    throw e
} catch (e: InvalidEntry) {
    e.reason
} catch (e: Exception) {
    failure
}

/** Up and down buttons for one row; plain buttons, so they work the same with a screen reader. */
@Composable
internal fun MoveButtons(name: String, first: Boolean, last: Boolean, onMove: (up: Boolean) -> Unit) {
    Row {
        for (up in listOf(true, false)) {
            val word = if (up) "up" else "down"
            IconButton(
                { onMove(up) }, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("move-$word-$name"),
                enabled = if (up) !first else !last,
            ) { Icon(Glyphs.ChevronRight, contentDescription = "Move $name $word", Modifier.rotate(if (up) -90f else 90f)) }
        }
    }
}

@Composable
internal fun ManageError(message: String, tag: String) {
    Text(
        message, Modifier.padding(top = 8.dp).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
    )
}
