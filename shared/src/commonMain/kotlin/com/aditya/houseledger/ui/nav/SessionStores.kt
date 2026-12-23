package com.aditya.houseledger.ui.nav

import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

/**
 * Holds the screen view models of the signed-in account. It is itself a ViewModel of the host (the activity), so it
 * survives rotation. The store is cleared when another account takes over, on [clear] (sign-out), and when the
 * host finishes for good.
 *
 * Pushed screens (entry detail, Recently deleted) get one too ([pushedOwner]), emptied when the stack is back at a tab.
 * The add/edit sheet gets a store of its own ([sheetOwner]) that is emptied when the sheet closes, so every opening
 * starts from a fresh form while a rotation with the sheet open keeps what was typed.
 */
class SessionStores : ViewModel() {
    private var key: String? = null
    private var store: ViewModelStore? = null
    private var owner: ViewModelStoreOwner? = null
    private var sheetStore: ViewModelStore? = null
    private var sheet: ViewModelStoreOwner? = null
    private var pushedStore: ViewModelStore? = null
    private var pushed: ViewModelStoreOwner? = null

    /**
     * The screens pushed over the tabs, oldest first. Held here (not in the composition) so a rotation on a pushed
     * screen comes back to it, together with that screen's view model. Emptied by [clear], which sign-out and a
     * change of account both run.
     */
    val pushedRoutes = mutableStateListOf<Route>()

    /** True while a pushed-screen store exists. */
    internal val hasPushedStore: Boolean get() = pushedStore != null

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

    /** The owner of the open add/edit sheet's view model. The same instance comes back until [releaseSheet] or [clear]. */
    fun sheetOwner(): ViewModelStoreOwner {
        sheet?.let { return it }
        val s = ViewModelStore()
        val o = object : ViewModelStoreOwner { override val viewModelStore = s }
        sheetStore = s
        sheet = o
        return o
    }

    /** Stops the add/edit sheet's view model; the next [sheetOwner] is a fresh one. */
    fun releaseSheet() {
        sheetStore?.clear()
        sheetStore = null
        sheet = null
    }

    /** The owner of the pushed screen's view model (entry detail, Recently deleted). Same instance until [releasePushed] or [clear]. */
    fun pushedOwner(): ViewModelStoreOwner {
        pushed?.let { return it }
        val s = ViewModelStore()
        val o = object : ViewModelStoreOwner { override val viewModelStore = s }
        pushedStore = s
        pushed = o
        return o
    }

    /** Stops the pushed screen's view model, so a screen that was left stops observing the database. */
    fun releasePushed() {
        pushedStore?.clear()
        pushedStore = null
        pushed = null
    }

    /**
     * Called when a pushed screen leaves the composition (after its exit animation). Releases the pushed store only if
     * nothing is pushed any more, so moving from one pushed screen to another keeps the store, and a screen that is
     * still fading out can keep using it until it is gone.
     */
    fun releasePushedIfIdle() {
        if (pushedRoutes.isEmpty()) releasePushed()
    }

    private val flows = mutableMapOf<Route, ViewModelStoreOwner>()

    /**
     * The owner of a one-off flow (backup export, restore) that holds a password or a whole backup in memory. Unlike
     * [pushedOwner] it ends as soon as [route] itself is left, so the next visit starts afresh; a rotation keeps it.
     */
    fun flowOwner(route: Route): ViewModelStoreOwner = flows.getOrPut(route) {
        val s = ViewModelStore()
        object : ViewModelStoreOwner { override val viewModelStore = s }
    }

    /** Ends the flows whose route is no longer on the stack. Called when a pushed screen leaves the composition. */
    fun releaseLeftFlows() {
        flows.keys.filter { it !in pushedRoutes }.forEach { flows.remove(it)?.viewModelStore?.clear() }
    }

    /** Stops every screen view model of the current account. */
    fun clear() {
        pushedRoutes.clear()
        releaseLeftFlows()
        releaseSheet()
        releasePushed()
        store?.clear()
        store = null
        owner = null
        key = null
    }

    override fun onCleared() = clear()
}
