package com.aditya.houseledger.ui.nav

import com.aditya.houseledger.platform.ExternalActions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import com.aditya.houseledger.ui.components.Glyphs
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.ui.add.AddEntrySheetHost
import com.aditya.houseledger.ui.add.AddEntryViewModel
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.DisposableEffect
import com.aditya.houseledger.ui.components.EmptyState
import com.aditya.houseledger.ui.components.EntryTransition
import com.aditya.houseledger.ui.components.LocalEntryTransition
import com.aditya.houseledger.ui.detail.EntryDetailRoute
import com.aditya.houseledger.ui.detail.EntryDetailViewModel
import com.aditya.houseledger.ui.detail.RecentlyDeletedRoute
import com.aditya.houseledger.ui.detail.RecentlyDeletedViewModel
import com.aditya.houseledger.ui.theme.LocalMotion
import com.aditya.houseledger.ui.home.HomeTab
import com.aditya.houseledger.ui.settings.AboutScreen
import com.aditya.houseledger.update.LocalUpdateCheck
import com.aditya.houseledger.ui.household.HouseholdRoute
import com.aditya.houseledger.ui.household.HouseholdViewModel
import com.aditya.houseledger.ui.household.JoinRoute
import com.aditya.houseledger.ui.household.JoinViewModel
import com.aditya.houseledger.ui.household.RemovedFromHouseholdScreen
import com.aditya.houseledger.ui.household.RemovedViewModel
import androidx.compose.foundation.layout.safeDrawingPadding
import com.aditya.houseledger.ui.health.ConflictHistoryRoute
import com.aditya.houseledger.ui.health.ConflictHistoryViewModel
import com.aditya.houseledger.ui.health.DataHealthRoute
import com.aditya.houseledger.ui.health.DataHealthViewModel
import com.aditya.houseledger.ui.health.ImportReportRoute
import com.aditya.houseledger.ui.health.ImportReportViewModel
import com.aditya.houseledger.ui.health.HealthFileActions
import com.aditya.houseledger.ui.health.LocalHealthFileActions
import com.aditya.houseledger.ui.health.PickerHealthFileActions
import com.aditya.houseledger.platform.LocalBackupPlatform
import com.aditya.houseledger.ui.backup.BackupExportRoute
import com.aditya.houseledger.ui.backup.BackupExportViewModel
import com.aditya.houseledger.ui.backup.RestoreRoute
import com.aditya.houseledger.ui.backup.RestoreSource
import com.aditya.houseledger.ui.backup.RestoreViewModel
import com.aditya.houseledger.ui.switching.CompareViewModel
import com.aditya.houseledger.ui.switching.SwitchingRoute
import com.aditya.houseledger.ui.manage.CategoriesRoute
import com.aditya.houseledger.ui.manage.CategoriesViewModel
import com.aditya.houseledger.ui.manage.TagsRoute
import com.aditya.houseledger.platform.LocalNotifier
import com.aditya.houseledger.ui.recurring.RecurringRoute
import com.aditya.houseledger.ui.recurring.RecurringViewModel
import com.aditya.houseledger.ui.manage.TagsViewModel
import com.aditya.houseledger.ui.manage.WalletsRoute
import com.aditya.houseledger.ui.manage.WalletsViewModel
import com.aditya.houseledger.ui.search.SearchFilters
import com.aditya.houseledger.ui.search.SearchRoute
import com.aditya.houseledger.ui.search.SearchViewModel
import com.aditya.houseledger.ui.components.ScreenTitle
import com.aditya.houseledger.ui.insights.InsightsTab
import com.aditya.houseledger.ui.budgets.BudgetsRoute
import com.aditya.houseledger.ui.budgets.BudgetsViewModel
import com.aditya.houseledger.ui.settings.LocalSettingsHost
import com.aditya.houseledger.ui.settings.MoreScreen
import com.aditya.houseledger.ui.settings.SettingsRoute
import com.aditya.houseledger.ui.settings.SettingsViewModel

/**
 * The signed-in app: four tabs behind a bottom bar, screens pushed over them, and the add-entry sheet over the
 * current tab. Back closes the sheet first, then a pushed screen, then returns to Home from any other tab.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalSharedTransitionApi::class)
@Composable
fun AppNav(session: AccountSession, stores: SessionStores, modifier: Modifier = Modifier, external: ExternalActions = remember { ExternalActions() }) {
    // Screen view models belong to the session, not to this composition, so a rotation keeps them.
    val storeOwner = remember(stores, session.user.uid) { stores.ownerFor(session.user.uid) }

    var tabIndex by rememberSaveable { mutableStateOf(0) }
    val tab = Tab.entries[tabIndex]
    // Held by the session stores, so a rotation on a pushed screen comes back to it; sign-out clears it.
    val pushed = stores.pushedRoutes
    // Saved, so a rotation with the sheet open comes back to the same form.
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var sheetEditId by rememberSaveable { mutableStateOf<String?>(null) }
    val openSheet: (String?) -> Unit = { id -> sheetEditId = id; sheetOpen = true }
    val addAsked by external.addEntry.collectAsState()
    LaunchedEffect(addAsked) {
        if (addAsked) {
            // A sheet that is already open keeps what was entered in it.
            if (!sheetOpen) openSheet(null)
            external.addEntryOpened()
        }
    }

    // Removed from the household: only the way out is left, and the backup screens it leads to.
    val removed by session.membershipLost.collectAsState()
    if (removed && Route.BackupExport !in pushed) {
        val vm = viewModel(viewModelStoreOwner = storeOwner, key = "removed") { RemovedViewModel(session) }
        RemovedFromHouseholdScreen(vm, onBackUp = { sheetOpen = false; pushed.clear(); pushed.add(Route.BackupExport) }, modifier = modifier.safeDrawingPadding())
        return
    }

    val overlayOpen = pushed.isNotEmpty()
    val pop: () -> Unit = { pushed.removeAt(pushed.lastIndex) }
    // The open sheet handles Back itself (it may need to ask before closing).
    BackHandler(enabled = !sheetOpen && pushed.isNotEmpty(), onBack = pop)
    BackHandler(enabled = !sheetOpen && !overlayOpen && tab != Tab.Home) { tabIndex = Tab.Home.ordinal }
    // A pushed screen's view model stops observing the database once the stack is back at a tab. That happens when the
    // last pushed screen leaves the composition (see PushedContent), not when the stack empties: the leaving screen is
    // still composed for its exit fade and must not be handed a fresh store.

    val motion = LocalMotion.current
    val screen: Screen = when {
        pushed.isNotEmpty() -> Screen.Pushed(pushed.last())
        else -> Screen.TabScreen(tab)
    }

    CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
    Box(modifier.fillMaxSize()) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!overlayOpen) BottomBar(selected = tab, onSelect = { tabIndex = it.ordinal }, onAdd = { openSheet(null) })
        },
    ) { padding ->
        val content: @Composable (Screen) -> Unit = { target ->
            when (target) {
                is Screen.Pushed -> SubScreen(titleOf(target.route), onBack = pop) {
                    PushedContent(target.route, session, stores, onEdit = openSheet, onOpen = { pushed.add(it) }, onHome = { pushed.clear(); tabIndex = Tab.Home.ordinal })
                }
                is Screen.TabScreen -> TabContent(
                    target.tab,
                    session = session,
                    onOpen = { pushed.add(it) },
                    onEdit = { openSheet(it) },
                    onAdd = { openSheet(null) },
                )
            }
        }
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (motion.reduced) {
                content(screen)
            } else {
                // A list row grows into its detail (and back); every other change of screen is instant.
                SharedTransitionLayout {
                    AnimatedContent(
                        targetState = screen,
                        transitionSpec = {
                            if (initialState.isEntryDetail() || targetState.isEntryDetail()) {
                                fadeIn(tween(240)) togetherWith fadeOut(tween(160))
                            } else {
                                EnterTransition.None togetherWith ExitTransition.None
                            }
                        },
                        label = "screen",
                    ) { target ->
                        CompositionLocalProvider(LocalEntryTransition provides EntryTransition(this@SharedTransitionLayout, this)) {
                            content(target)
                        }
                    }
                }
            }
        }
    }

    if (sheetOpen) {
        // The sheet's view model lives in its own store, emptied when the sheet closes, so each opening starts fresh.
        val sheetVm = viewModel(viewModelStoreOwner = stores.sheetOwner(), key = "add-entry") { AddEntryViewModel(session, sheetEditId) }
        AddEntrySheetHost(
            vm = sheetVm,
            onClose = {
                sheetOpen = false
                stores.releaseSheet()
            },
        )
    }
    }
    }
}

/** What is on screen: a pushed route, or a tab. Keyed by value so a leaving screen keeps its own content. */
private sealed interface Screen {
    data class Pushed(val route: Route) : Screen
    data class TabScreen(val tab: Tab) : Screen
}

private fun Screen.isEntryDetail() = this is Screen.Pushed && route is Route.EntryDetail

@Composable
private fun PushedContent(route: Route, session: AccountSession, stores: SessionStores, onEdit: (String) -> Unit, onOpen: (Route) -> Unit, onHome: () -> Unit) {
    // Keyed by route too: with reduced motion one pushed screen replaces another without leaving the composition.
    DisposableEffect(stores, route) { onDispose { stores.releasePushedIfIdle(); stores.releaseLeftFlows() } }
    when (route) {
        is Route.EntryDetail -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "entry-${route.id}") { EntryDetailViewModel(session, route.id) }
            EntryDetailRoute(vm, onEdit = onEdit)
        }
        Route.RecentlyDeleted -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "recently-deleted") { RecentlyDeletedViewModel(session) }
            RecentlyDeletedRoute(vm)
        }
        Route.Search -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "search") { SearchViewModel(session) }
            SearchRoute(vm, onOpenEntry = { onOpen(Route.EntryDetail(it)) })
        }
        Route.DataHealth -> {
            val files = healthFiles(stores)
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "data-health") { DataHealthViewModel(session, files = { files }) }
            DataHealthRoute(
                vm, files,
                onOpenImportReport = { onOpen(Route.ImportReport) },
                onOpenConflicts = { onOpen(Route.ConflictHistory) },
            )
        }
        Route.ImportReport -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "import-report") { ImportReportViewModel(session) }
            ImportReportRoute(vm, onOpenConflicts = { onOpen(Route.ConflictHistory) })
        }
        Route.ConflictHistory -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "conflict-history") { ConflictHistoryViewModel(session) }
            ConflictHistoryRoute(vm)
        }
        Route.Switching -> {
            val files = healthFiles(stores)
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "switching") { CompareViewModel(session, files = { files }) }
            SwitchingRoute(vm, files)
        }
        Route.BackupExport -> {
            val platform = LocalBackupPlatform.current
            if (platform == null) NoPicker() else {
                val vm = viewModel(viewModelStoreOwner = stores.flowOwner(route), key = "backup-export") { BackupExportViewModel(session, platform) }
                BackupExportRoute(vm, onRestore = { onOpen(Route.Restore(RestoreSource.File.encoded())) })
            }
        }
        is Route.Restore -> {
            val platform = LocalBackupPlatform.current
            val source = RestoreSource.decode(route.source)
            if (platform == null && source is RestoreSource.File) NoPicker() else {
                val vm = viewModel(viewModelStoreOwner = stores.flowOwner(route), key = "restore") { RestoreViewModel(session, source, platform?.files) }
                RestoreRoute(vm)
            }
        }
        Route.Categories -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "categories") { CategoriesViewModel(session) }
            CategoriesRoute(vm)
        }
        Route.Recurring -> {
            val notifier = LocalNotifier.current
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "recurring") { RecurringViewModel(session, notifier) }
            RecurringRoute(vm)
        }
        Route.About -> {
            val updates = LocalUpdateCheck.current
            AboutScreen(updates, updates?.currentVersion ?: LocalSettingsHost.current?.version.orEmpty())
        }
        Route.Household -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "household") { HouseholdViewModel(session) }
            HouseholdRoute(vm, onJoin = { onOpen(Route.JoinHousehold) })
        }
        Route.JoinHousehold -> {
            val vm = viewModel(viewModelStoreOwner = stores.flowOwner(route), key = "join-household") { JoinViewModel(session) }
            JoinRoute(vm, onBackUp = { onOpen(Route.BackupExport) }, onJoined = onHome)
        }
        Route.Wallets -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "wallets") { WalletsViewModel(session) }
            WalletsRoute(vm)
        }
        Route.Tags -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "tags") { TagsViewModel(session) }
            TagsRoute(vm, onShowEntries = { onOpen(Route.TagEntries(it)) })
        }
        is Route.TagEntries -> {
            val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "tag-${route.tagId}") {
                SearchViewModel(session, initial = SearchFilters(tagIds = setOf(route.tagId)))
            }
            SearchRoute(vm, onOpenEntry = { onOpen(Route.EntryDetail(it)) })
        }
        Route.Settings -> {
            val host = LocalSettingsHost.current
            if (host == null) EmptyState("No settings here", "This device doesn't offer any settings.") else {
                val vm = viewModel(viewModelStoreOwner = stores.pushedOwner(), key = "settings") { SettingsViewModel(session, host) }
                SettingsRoute(vm, onBackUp = { onOpen(Route.BackupExport) }, onDataHealth = { onOpen(Route.DataHealth) })
            }
        }
        else -> EmptyState("Not built yet", "This screen arrives in a later step.")
    }
}

/**
 * What Data health and Switching use for files. It holds only the host's picker and the session's own stack, both of which
 * outlive a rotation, so a view model may keep it.
 */
@Composable
private fun healthFiles(stores: SessionStores): HealthFileActions {
    val platform = LocalBackupPlatform.current ?: return LocalHealthFileActions.current
    return remember(platform, stores) { PickerHealthFileActions(platform.files) { stores.pushedRoutes.add(it) } }
}

@Composable
private fun NoPicker() = EmptyState("No file picker", "This device can't open or save files from the app.")

@Composable
private fun TabContent(
    tab: Tab,
    session: AccountSession,
    onOpen: (Route) -> Unit,
    onEdit: (String) -> Unit,
    onAdd: () -> Unit,
) {
    if (tab == Tab.Home) {
        // Home draws its own greeting, tagged title-home.
        HomeTab(
            session,
            onOpenEntry = { onOpen(Route.EntryDetail(it)) },
            onEditEntry = onEdit,
            onOpenDataHealth = { onOpen(Route.DataHealth) },
            onBackUpNow = { onOpen(Route.BackupExport) },
            onAddEntry = onAdd,
            onOpenSearch = { onOpen(Route.Search) },
            onOpenAbout = { onOpen(Route.About) },
        )
        return
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle(tab.label, "title-${tab.name.lowercase()}")
        Box(Modifier.weight(1f)) {
            when (tab) {
                Tab.Home -> Unit
                Tab.Insights -> InsightsTab(session)
                Tab.Budgets -> {
                    val notifier = LocalNotifier.current
                    BudgetsRoute(viewModel(key = "budgets") { BudgetsViewModel(session, notifier) })
                }
                Tab.More -> MoreScreen(onOpen = onOpen)
            }
        }
    }
}

/** A pushed screen: a back button and a title above [content]. */
@Composable
private fun SubScreen(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)) {
                Icon(Glyphs.Back, contentDescription = "Back")
            }
            Text(title, Modifier.testTag("sub-title").semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

private fun titleOf(route: Route): String = when (route) {
    Route.DataHealth -> "Data health"
    Route.BackupExport -> "Backup"
    Route.Switching -> "Switching from the old app"
    Route.Settings -> "Settings"
    Route.Categories -> "Categories"
    Route.Wallets -> "Wallets"
    Route.Household -> "Household"
    Route.About -> "About"
    Route.JoinHousehold -> "Join a household"
    Route.Tags -> "Tags"
    Route.Recurring -> "Recurring entries"
    is Route.TagEntries -> "Search"
    Route.RecentlyDeleted -> "Recently deleted"
    Route.Search -> "Search"
    Route.ImportReport -> "Import report"
    Route.ConflictHistory -> "Conflict history"
    is Route.Restore -> "Restore"
    is Route.EntryDetail -> "Entry"
    else -> ""
}
