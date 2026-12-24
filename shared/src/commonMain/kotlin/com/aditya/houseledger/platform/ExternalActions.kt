package com.aditya.houseledger.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** "Add entry" from the widget, the Quick Settings tile or the app shortcut. It waits here until the app can show the sheet. */
class ExternalActions {
    private val pending = MutableStateFlow(false)
    val addEntry: StateFlow<Boolean> = pending.asStateFlow()

    fun requestAddEntry() {
        pending.value = true
    }

    fun addEntryOpened() {
        pending.value = false
    }
}
