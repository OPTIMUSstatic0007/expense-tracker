@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.aditya.houseledger.ui.add

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aditya.houseledger.data.EntryKind
import com.aditya.houseledger.data.CategoryKind
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.manage.CategoryDraft
import com.aditya.houseledger.ui.manage.CategoryEditorDialog
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.platform.LocalHaptics
import com.aditya.houseledger.ui.theme.LocalHlColors
import com.aditya.houseledger.ui.theme.LocalMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * The "type it" line of the sheet. A later plan supplies one that turns a typed sentence into form fields; until a
 * binding is provided the line is not shown at all.
 */
fun interface QuickAddBinding {
    /** Returns [current] with whatever [text] says filled in. */
    fun apply(text: String, current: AddEntryState): AddEntryState
}

/** Categories shown before "+ more". */
private const val VISIBLE_CATEGORIES = 8

/**
 * The add/edit sheet: springs up over the current screen (instantly with reduced motion), asks before throwing away
 * anything that was typed, and calls [onClose] once it is gone, whether saved or cancelled.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun AddEntrySheetHost(
    vm: AddEntryViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    quickAdd: QuickAddBinding? = null,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    var confirming by remember { mutableStateOf(false) }
    // Set once the sheet is on its way out on purpose, so the dirty check no longer stops it.
    val leaving = remember { mutableStateOf(false) }
    val closed = remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            if (target == SheetValue.Hidden && !leaving.value && vm.isDirty) {
                confirming = true
                false
            } else {
                true
            }
        },
    )
    val finish: () -> Unit = {
        if (!closed.value) {
            closed.value = true
            onClose()
        }
    }
    val closeNow: () -> Unit = {
        leaving.value = true
        scope.launch {
            if (!motion.reduced) {
                try {
                    sheetState.hide()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Already gone.
                }
            }
            finish()
        }
    }
    val requestClose: () -> Unit = { if (vm.isDirty) confirming = true else closeNow() }
    val save: () -> Unit = {
        scope.launch {
            if (vm.save()) {
                haptics.confirm()
                closeNow()
            }
        }
    }
    BackHandler(enabled = !confirming) { requestClose() }

    val content: @Composable () -> Unit = {
        AddEntryContent(vm, onSave = save, onCancel = requestClose, quickAdd = quickAdd, onDragDown = requestClose)
    }
    if (motion.reduced) {
        InstantSheet(onScrimTap = requestClose, modifier = modifier) { content() }
    } else {
        ModalBottomSheet(
            onDismissRequest = finish,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = modifier,
        ) { content() }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Discard this entry?") },
            text = { Text("What you entered will be lost.") },
            confirmButton = {
                TextButton(onClick = { confirming = false; closeNow() }, Modifier.heightIn(min = 48.dp)) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }, Modifier.heightIn(min = 48.dp)) { Text("Keep editing") }
            },
        )
    }
}

/** A bottom sheet that appears and goes in one frame. Swiping its handle down, or tapping outside it, asks to close. */
@Composable
private fun InstantSheet(onScrimTap: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val maxSheetHeight = maxHeight * 0.94f
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)).testTag("sheet-scrim").semantics { contentDescription = "Close" }
                .clickable(onClickLabel = "Close", role = Role.Button, onClick = onScrimTap),
        )
        Surface(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = maxSheetHeight)
                .navigationBarsPadding().imePadding(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 1.dp,
        ) {
            Column { content() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun AddEntryContent(
    vm: AddEntryViewModel,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onDragDown: () -> Unit,
    quickAdd: QuickAddBinding?,
) {
    val ui by vm.ui.collectAsState()
    val form = ui.form
    val haptics = LocalHaptics.current
    val title = if (form.editingId == null) "Add entry" else "Edit entry"

    Column(Modifier.fillMaxWidth().testTag("add-sheet").semantics { paneTitle = title }) {
        DragHandleArea(onDragDown)
        when {
            ui.loading -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                Text("Opening…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ui.cannotEdit -> Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("This entry can't be edited here.", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Balance adjustments and deleted entries are changed from Data health or Recently deleted.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onCancel, Modifier.heightIn(min = 48.dp)) { Text("Close") }
            }
            else -> {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                ) {
                    if (quickAdd != null) {
                        var typed by rememberSaveable { mutableStateOf("") }
                        OutlinedTextField(
                            value = typed,
                            onValueChange = { typed = it; vm.update { f -> quickAdd.apply(it, f) } },
                            label = { Text("Type it") },
                            placeholder = { Text("chai 20 cash") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("type-it"),
                        )
                        Spacer(Modifier.height(8.dp))
                    }

                    KindSwitch(form.kind) { haptics.tick(); vm.setKind(it) }

                    AmountBlock(form, error = form.errors[Field.AMOUNT])
                    NumberPad(onKey = { haptics.tick(); vm.press(it) })

                    if (form.kind != EntryKind.TRANSFER) {
                        SectionHeader("Category", form.errors[Field.CATEGORY], "error-category")
                        var adding by rememberSaveable { mutableStateOf(false) }
                        CategoryChips(ui.categories, form.categoryId, onPick = vm::setCategory, onNew = { adding = true })
                        if (adding) {
                            CategoryEditorDialog(
                                title = "New category",
                                start = CategoryDraft(kind = if (form.kind == EntryKind.INCOME) CategoryKind.INCOME else CategoryKind.EXPENSE),
                                onSave = { draft -> vm.addCategory(draft).also { if (it == null) adding = false } },
                                onDismiss = { adding = false },
                                ideas = true,
                                taken = ui.categoryNames,
                            )
                        }
                    }

                    val fromLabel = when (form.kind) {
                        EntryKind.INCOME -> "Received in"
                        EntryKind.TRANSFER -> "From"
                        else -> "Paid from"
                    }
                    SectionHeader(fromLabel, null, "error-wallet")
                    WalletChips(ui.wallets, form.walletId, onPick = vm::setWallet)
                    if (form.kind == EntryKind.TRANSFER) {
                        SectionHeader("To", form.errors[Field.TO_WALLET], "error-to-wallet")
                        WalletChips(ui.wallets.filter { it.id != form.walletId }, form.toWalletId, onPick = vm::setToWallet)
                    }

                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = form.note,
                        onValueChange = vm::setNote,
                        label = { Text("Note") },
                        minLines = 1,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth().testTag("note-field"),
                    )

                    MetaRow(vm, form.occurredAt, form.payee, form.tagNames)
                    Spacer(Modifier.height(12.dp))
                }
                ui.error?.let {
                    Text(
                        it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 20.dp).testTag("error-save").semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Button(
                    onClick = onSave,
                    enabled = !ui.saving && !ui.saved,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).heightIn(min = 52.dp).testTag("save"),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(form.saveLabel, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

/** The grab handle. Dragging it down asks to close, which is how the sheet is swiped away when motion is reduced. */
@Composable
private fun DragHandleArea(onDragDown: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sheet-handle")
            .pointerInput(Unit) {
                var travelled = 0f
                detectVerticalDragGestures(
                    onDragStart = { travelled = 0f },
                    onDragEnd = { if (travelled > 24.dp.toPx()) onDragDown() },
                    onDragCancel = { travelled = 0f },
                ) { _, dy -> travelled += dy }
            }
            .semantics { contentDescription = "Drag down to close" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(width = 38.dp, height = 4.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.outlineVariant))
    }
}

@Composable
private fun KindSwitch(selected: EntryKind, onSelect: (EntryKind) -> Unit) {
    val colours = LocalHlColors.current
    val options = listOf(EntryKind.EXPENSE to "Expense", EntryKind.INCOME to "Income", EntryKind.TRANSFER to "Transfer")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(3.dp),
    ) {
        options.forEach { (kind, label) ->
            val on = kind == selected
            val tint = when (kind) {
                EntryKind.EXPENSE -> colours.expense
                EntryKind.INCOME -> colours.income
                else -> colours.accent
            }
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(11.dp))
                    .background(if (on) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent)
                    .selectable(selected = on, role = Role.RadioButton, onClick = { onSelect(kind) })
                    .testTag("kind-${kind.name.lowercase()}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge,
                    color = if (on) tint else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AmountBlock(form: AddEntryState, error: String?) {
    val colours = LocalHlColors.current
    val tint = when (form.kind) {
        EntryKind.INCOME -> colours.income
        EntryKind.TRANSFER -> colours.accent
        else -> colours.expense
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            "₹${form.amount.display}",
            modifier = Modifier.testTag("amount").semantics { contentDescription = "Amount, ₹${form.amount.display}" },
            style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.ExtraBold,
            color = if (form.amount.text.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else tint,
            textAlign = TextAlign.Center, maxLines = 1,
        )
        if (error != null) {
            Text(
                error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("error-amount").semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private val padRows: List<List<PadKey>> = listOf(
    listOf(1, 2, 3).map { PadKey.Digit(it) },
    listOf(4, 5, 6).map { PadKey.Digit(it) },
    listOf(7, 8, 9).map { PadKey.Digit(it) },
    listOf(PadKey.Dot, PadKey.Digit(0), PadKey.Backspace),
)

@Composable
private fun NumberPad(onKey: (PadKey) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        padRows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { key ->
                    val (label, description, tag) = when (key) {
                        is PadKey.Digit -> Triple("${key.value}", "${key.value}", "pad-${key.value}")
                        PadKey.Dot -> Triple(".", "Decimal point", "pad-dot")
                        PadKey.Backspace -> Triple("⌫", "Delete last digit", "pad-back")
                    }
                    Box(
                        Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .clickable(role = Role.Button, onClickLabel = description) { onKey(key) }
                            .semantics { contentDescription = description }
                            .testTag(tag),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(label: String, error: String?, errorTag: String) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label.uppercase(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (error != null) {
            Spacer(Modifier.weight(1f))
            Text(
                error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(errorTag).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryChips(categories: List<CategoryEntity>, selectedId: String?, onPick: (String?) -> Unit, onNew: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val shown = when {
        expanded || categories.size <= VISIBLE_CATEGORIES -> categories
        else -> {
            val top = categories.take(VISIBLE_CATEGORIES)
            // A pick from further down the list stays visible after "+ more" is folded away.
            top + categories.filter { it.id == selectedId && it !in top }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        shown.forEach { c ->
            SelectChip(
                label = "${c.emoji} ${c.name}".trim(), selected = c.id == selectedId,
                modifier = Modifier.testTag("category-${c.name}"),
            ) { onPick(if (c.id == selectedId) null else c.id) }
        }
        if (categories.size > VISIBLE_CATEGORIES) {
            ActionChip(if (expanded) "Show fewer" else "+ more", Modifier.testTag("category-more")) { expanded = !expanded }
        }
        ActionChip("+ New", Modifier.testTag("category-new").semantics { contentDescription = "New category" }, onNew)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WalletChips(wallets: List<WalletEntity>, selectedId: String?, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        wallets.forEach { w ->
            SelectChip(label = w.name, selected = w.id == selectedId, modifier = Modifier.testTag("wallet-${w.name}")) { onPick(w.id) }
        }
    }
}

/** A single-choice chip. Pops when it becomes selected, unless motion is reduced. The whole 48 dp row is the touch target. */
@Composable
private fun SelectChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val scale = remember { Animatable(1f) }
    var was by remember { mutableStateOf(selected) }
    LaunchedEffect(selected) {
        if (selected && !was && !motion.reduced) {
            scale.animateTo(1.12f, tween(110))
            scale.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
        }
        was = selected
    }
    Box(
        modifier.heightIn(min = 48.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value },
            shape = RoundedCornerShape(20.dp),
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        ) {
            Text(
                label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
            )
        }
    }
}

/** A chip that does something instead of choosing something: "+ more", the date, the payee. */
@Composable
private fun ActionChip(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Text(
                label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun MetaRow(vm: AddEntryViewModel, occurredAt: Long, payee: String, tags: List<String>) {
    var payeeOpen by rememberSaveable { mutableStateOf(false) }
    var tagOpen by rememberSaveable { mutableStateOf(false) }
    var pickingDate by remember { mutableStateOf(false) }
    val zone = vm.zoneId

    FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionChip("Date: ${dateLabel(occurredAt, vm.nowMs(), zone)}", Modifier.testTag("chip-date")) { pickingDate = true }
        ActionChip(if (payee.isBlank()) "Payee" else "Payee: $payee", Modifier.testTag("chip-payee")) { payeeOpen = !payeeOpen }
        ActionChip("# tag", Modifier.testTag("chip-tag")) { tagOpen = !tagOpen }
        tags.forEach { t ->
            Box(
                Modifier.heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = "Remove tag $t") { vm.removeTag(t) }
                    .padding(vertical = 7.dp).semantics { contentDescription = "Tag $t, remove" },
                contentAlignment = Alignment.Center,
            ) {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                    Text("#$t  ✕", Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    if (payeeOpen) {
        OutlinedTextField(
            value = payee, onValueChange = vm::setPayee, label = { Text("Payee") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("payee-field"),
        )
    }
    if (tagOpen) {
        var draft by rememberSaveable { mutableStateOf("") }
        val add = { if (draft.isNotBlank()) { vm.addTag(draft); draft = "" } }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it }, label = { Text("Tag") }, singleLine = true,
                modifier = Modifier.weight(1f).testTag("tag-field"),
            )
            TextButton(onClick = add, Modifier.heightIn(min = 48.dp).testTag("tag-add")) { Text("Add tag") }
        }
    }
    if (pickingDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis = localDateOf(occurredAt, zone).toUtcMidnightMs())
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.selectedDateMillis?.let { vm.setDate(withDate(occurredAt, it, zone)) }
                        pickingDate = false
                    },
                    Modifier.heightIn(min = 48.dp),
                ) { Text("Set date") }
            },
            dismissButton = { TextButton(onClick = { pickingDate = false }, Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

private val monthNames = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

private fun localDateOf(epochMs: Long, zone: TimeZone): LocalDate =
    Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone).date

private fun LocalDate.toUtcMidnightMs(): Long = atTime(LocalTime(0, 0)).toInstant(TimeZone.UTC).toEpochMilliseconds()

/** "Today", "Yesterday", or "12 Dec" (with the year when it is not this year). */
internal fun dateLabel(epochMs: Long, nowMs: Long, zone: TimeZone): String {
    val day = localDateOf(epochMs, zone)
    val today = localDateOf(nowMs, zone)
    val days = today.toEpochDays() - day.toEpochDays()
    return when {
        days == 0L -> "Today"
        days == 1L -> "Yesterday"
        day.year == today.year -> "${day.dayOfMonth} ${monthNames[day.monthNumber - 1]}"
        else -> "${day.dayOfMonth} ${monthNames[day.monthNumber - 1]} ${day.year}"
    }
}

/** [current]'s time of day on the calendar day the date picker returned ([pickedUtcMs] is that day at UTC midnight). */
internal fun withDate(current: Long, pickedUtcMs: Long, zone: TimeZone): Long {
    val picked = Instant.fromEpochMilliseconds(pickedUtcMs).toLocalDateTime(TimeZone.UTC).date
    val time = Instant.fromEpochMilliseconds(current).toLocalDateTime(zone).time
    return picked.atTime(time).toInstant(zone).toEpochMilliseconds()
}
