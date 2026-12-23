package com.aditya.houseledger.ui.manage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.manage.TagNames
import com.aditya.houseledger.manage.TagRepository
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.components.EmptyState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TagRow(val id: String, val name: String, val uses: Int)
data class TagsUi(val loading: Boolean = true, val tags: List<TagRow> = emptyList(), val error: String? = null)

class TagsViewModel(session: AccountSession) : ViewModel() {
    private val repository = TagRepository(session)
    private val _state = MutableStateFlow(TagsUi())
    val state: StateFlow<TagsUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                combine(session.db.tagDao().observeAll(), session.db.entryTagDao().observeUses()) { tags, uses ->
                    val byTag = uses.associate { it.tagId to it.uses }
                    tags.filter { it.sync.deletedAt == null }.map { TagRow(it.id, it.name, byTag[it.id] ?: 0) }.sortedBy { it.name.lowercase() }
                }.collect { rows -> _state.update { it.copy(loading = false, tags = rows) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = "Couldn't load your tags. Go back and open this screen again.") }
            }
        }
    }

    /** Renames, or merges into the tag that already has that name. Runs to the end even if the screen goes away. */
    suspend fun rename(id: String, name: String): String? = viewModelScope.async {
        manageWrite("Couldn't rename the tag. Try again.") { repository.rename(id, name) }
    }.await()
}

/** The tags with how many entries each has: tap one to see its entries, or rename it. */
@Composable
fun TagsRoute(vm: TagsViewModel, onShowEntries: (String) -> Unit, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    if (ui.tags.isEmpty() && !ui.loading && ui.error == null) {
        EmptyState("No tags yet", "Add one with \"# tag\" when you add an entry, for example trip or diwali.")
        return
    }
    LazyColumn(modifier.fillMaxSize().testTag("tags"), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        ui.error?.let { message -> item("error") { ManageError(message, "tags-error") } }
        items(ui.tags, key = { it.id }) { t ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.weight(1f).heightIn(min = 56.dp).clickable(onClickLabel = "Show entries", role = Role.Button) { onShowEntries(t.id) }
                        .padding(vertical = 6.dp).testTag("tag-row-${t.name}"),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("#${t.name}", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        if (t.uses == 1) "1 entry" else "${t.uses} entries",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    { renaming = t.id }, Modifier.heightIn(min = 48.dp).testTag("tag-rename-${t.name}").semantics { contentDescription = "Rename ${t.name}" },
                ) { Text("Rename") }
            }
        }
    }
    ui.tags.firstOrNull { it.id == renaming }?.let { tag ->
        RenameDialog(tag, ui.tags, onSave = { name -> vm.rename(tag.id, name).also { if (it == null) renaming = null } }, onDismiss = { renaming = null })
    }
}

@Composable
private fun RenameDialog(tag: TagRow, all: List<TagRow>, onSave: suspend (String) -> String?, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(tag.name) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val into = all.firstOrNull { it.id != tag.id && TagNames.same(it.name, name) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Rename #${tag.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    name, { name = it; error = null }, label = { Text("Tag") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("tag-name"),
                )
                if (into != null) {
                    Text(
                        "You already have #${into.name}. The entries of #${tag.name} will move to it. This can't be undone in one step.",
                        Modifier.testTag("tag-merge"), style = MaterialTheme.typography.bodyMedium,
                    )
                }
                error?.let { ManageError(it, "tag-error") }
            }
        },
        confirmButton = {
            TextButton(
                {
                    saving = true
                    scope.launch {
                        try {
                            error = onSave(name)
                        } finally {
                            saving = false
                        }
                    }
                },
                Modifier.heightIn(min = 48.dp).testTag("tag-save"), enabled = !saving,
            ) { Text(if (into != null) "Merge" else "Save") }
        },
        dismissButton = {
            TextButton(onDismiss, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("tag-cancel"), enabled = !saving) { Text("Cancel") }
        },
    )
}
