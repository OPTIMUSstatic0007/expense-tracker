package com.aditya.houseledger.ui.nav

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

/**
 * Holds the screen view models of the signed-in account. It is itself a ViewModel of the host (the activity), so it
 * survives rotation. The store is cleared when another account takes over, on [clear] (sign-out), and when the
 * host finishes for good.
 */
class SessionStores : ViewModel() {
    private var key: String? = null
    private var store: ViewModelStore? = null
    private var owner: ViewModelStoreOwner? = null

    /** The owner for [uid]'s screens. The same instance comes back until the uid changes or [clear] runs. */
    fun ownerFor(uid: String): ViewModelStoreOwner {
        if (key != uid) clear()
        owner?.let { return it }
        val s = ViewModelStore()
        val o = object : ViewModelStoreOwner { override val viewModelStore = s }
        key = uid
        store = s
        owner = o
        return o
    }

    /** Stops every screen view model of the current account. */
    fun clear() {
        store?.clear()
        store = null
        owner = null
        key = null
    }

    override fun onCleared() = clear()
}
