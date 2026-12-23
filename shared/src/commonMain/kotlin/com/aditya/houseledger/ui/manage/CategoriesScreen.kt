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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.manage.CategoryDraft

/** Editor value for "a new category", next to the ids of existing ones. */
private const val NEW = ""

/** The user's categories: add one, tap one to change it, hide the ones that aren't needed. */
@Composable
fun CategoriesRoute(vm: CategoriesViewModel, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    var ordering by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier.fillMaxSize().testTag("categories"),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
    ) {
        item("add") {
            Column {
                Button({ editing = NEW }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("category-add")) { Text("Add a category") }
                if (ui.shown.size > 1) {
                    TextButton({ ordering = !ordering }, Modifier.heightIn(min = 48.dp).testTag("category-order")) { Text(if (ordering) "Done" else "Change order") }
                }
            }
        }
        ui.error?.let { message ->
            item("error") {
                Text(
                    message, Modifier.padding(top = 8.dp).testTag("categories-error").semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                )
            }
        }
        itemsIndexed(ui.shown, key = { _, c -> c.id }) { i, c ->
            CategoryRow(
                c, "Hide", { editing = c.id }, { vm.setHidden(c.id, true) },
                move = if (ordering) ({ MoveButtons(c.name, i == 0, i == ui.shown.lastIndex) { up -> vm.move(c.id, up) } }) else null,
            )
        }
        if (ui.hidden.isNotEmpty()) {
            item("hidden") {
                Column(Modifier.padding(top = 16.dp)) {
                    Text("Hidden", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        "Not offered for new entries. Old entries keep them.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(ui.hidden, key = { it.id }) { CategoryRow(it, "Show", { editing = it.id }, { vm.setHidden(it.id, false) }) }
        }
    }

    val all = ui.shown + ui.hidden
    val id = editing
    val target = all.firstOrNull { it.id == id }
    if (id == NEW || target != null) {
        CategoryEditorDialog(
            title = if (target == null) "New category" else "Change category",
            start = target?.let { CategoryDraft(it.name, it.emoji, it.kind) } ?: CategoryDraft(),
            onSave = { draft -> vm.save(target?.id, draft).also { if (it == null) editing = null } },
            onDismiss = { editing = null },
            ideas = target == null,
            taken = all.mapTo(mutableSetOf()) { it.name },
        )
    }
}

@Composable
private fun CategoryRow(c: CategoryEntity, action: String, onEdit: () -> Unit, onAction: () -> Unit, move: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 56.dp).clickable(onClickLabel = "Change", role = Role.Button, onClick = onEdit).testTag("category-row-${c.name}"),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(c.emoji, style = MaterialTheme.typography.titleLarge)
            Column {
                Text(c.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                Text(kindLabel(c.kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (move != null) move() else TextButton(
            onAction,
            Modifier.heightIn(min = 48.dp).testTag("category-${action.lowercase()}-${c.name}").semantics { contentDescription = "$action ${c.name}" },
        ) { Text(action) }
    }
}
