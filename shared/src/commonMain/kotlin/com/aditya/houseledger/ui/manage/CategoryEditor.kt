package com.aditya.houseledger.ui.manage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.manage.CategoryDraft
import com.aditya.houseledger.manage.MAX_CATEGORY_EMOJI
import com.aditya.houseledger.manage.MAX_CATEGORY_NAME
import kotlinx.coroutines.launch

/** Ready-made ideas for a new category; tapping one fills the form, which can still be changed. */
internal val CATEGORY_IDEAS = listOf(
    CategoryDraft("Refund", "\u21A9\uFE0F", CategoryKind.BOTH),
    CategoryDraft("Loan", "\uD83E\uDD1D", CategoryKind.BOTH),
    CategoryDraft("Business", "\uD83C\uDFE2", CategoryKind.BOTH),
    CategoryDraft("Shopping", "\uD83D\uDECD\uFE0F", CategoryKind.EXPENSE),
    CategoryDraft("Travel", "\uD83D\uDE95", CategoryKind.EXPENSE),
    CategoryDraft("Eating out", "\uD83C\uDF7D\uFE0F", CategoryKind.EXPENSE),
    CategoryDraft("School", "\uD83C\uDF93", CategoryKind.EXPENSE),
    CategoryDraft("Gift", "\uD83C\uDF81", CategoryKind.BOTH),
)

internal fun kindLabel(kind: CategoryKind) = when (kind) {
    CategoryKind.EXPENSE -> "Money going out"
    CategoryKind.INCOME -> "Money coming in"
    CategoryKind.BOTH -> "Both"
}

/**
 * The form for a new category or for changing one. [onSave] returns null when it worked (the caller closes the
 * dialog), or the sentence to show. [taken] holds names already in use, so no idea offers one of them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoryEditorDialog(
    title: String,
    start: CategoryDraft,
    onSave: suspend (CategoryDraft) -> String?,
    onDismiss: () -> Unit,
    ideas: Boolean = false,
    taken: Set<String> = emptySet(),
) {
    var name by rememberSaveable { mutableStateOf(start.name) }
    var emoji by rememberSaveable { mutableStateOf(start.emoji) }
    var kind by rememberSaveable { mutableStateOf(start.kind.name) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val offered = CATEGORY_IDEAS.filter { idea -> taken.none { it.equals(idea.name, ignoreCase = true) } }
                if (ideas && offered.isNotEmpty()) {
                    Text("Tap an idea or type your own", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        offered.forEach { idea ->
                            SuggestionChip(
                                onClick = { name = idea.name; emoji = idea.emoji; kind = idea.kind.name; error = null },
                                label = { Text("${idea.emoji} ${idea.name}") },
                                modifier = Modifier.testTag("idea-${idea.name}"),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    name, { name = it.take(MAX_CATEGORY_NAME); error = null }, label = { Text("Name") }, singleLine = true,
                    isError = error != null, modifier = Modifier.fillMaxWidth().testTag("category-name"),
                )
                OutlinedTextField(
                    emoji, { emoji = it.take(MAX_CATEGORY_EMOJI) }, label = { Text("Emoji (optional)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("category-emoji"),
                )
                Column(Modifier.selectableGroup()) {
                    CategoryKind.entries.forEach { k ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(kind == k.name, role = Role.RadioButton) { kind = k.name }
                                .testTag("category-kind-${k.name.lowercase()}"),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(kind == k.name, onClick = null)
                            Text(kindLabel(k), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                error?.let {
                    Text(
                        it, Modifier.testTag("category-error").semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            error = onSave(CategoryDraft(name, emoji, CategoryKind.valueOf(kind)))
                        } finally {
                            saving = false
                        }
                    }
                },
                Modifier.heightIn(min = 48.dp).testTag("category-save"), enabled = !saving,
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onDismiss, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("category-cancel"), enabled = !saving) { Text("Cancel") }
        },
    )
}
