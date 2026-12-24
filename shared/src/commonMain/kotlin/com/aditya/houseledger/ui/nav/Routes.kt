package com.aditya.houseledger.ui.nav

import kotlinx.serialization.Serializable

/** Every destination of the app. The four tabs are top level; the rest are pushed or shown as a sheet. */
@Serializable
sealed interface Route {
    @Serializable data object Home : Route
    @Serializable data object Insights : Route
    @Serializable data object Budgets : Route
    @Serializable data object More : Route

    /** Shown as a bottom sheet over the current tab. [editId] is the entry being edited, or null for a new one. */
    @Serializable data class AddEntry(val editId: String? = null) : Route
    @Serializable data class EntryDetail(val id: String) : Route
    @Serializable data object RecentlyDeleted : Route
    @Serializable data object Search : Route
    @Serializable data object DataHealth : Route
    @Serializable data object ImportReport : Route
    @Serializable data object ConflictHistory : Route
    @Serializable data object Switching : Route
    @Serializable data object BackupExport : Route
    @Serializable data class Restore(val source: String) : Route
    @Serializable data object Settings : Route
    @Serializable data object Categories : Route
    @Serializable data object Wallets : Route
    @Serializable data object Tags : Route
    @Serializable data object Recurring : Route
    @Serializable data object Household : Route
    @Serializable data object About : Route
    @Serializable data object JoinHousehold : Route
    /** Search, already narrowed to one tag. */
    @Serializable data class TagEntries(val tagId: String) : Route
}
