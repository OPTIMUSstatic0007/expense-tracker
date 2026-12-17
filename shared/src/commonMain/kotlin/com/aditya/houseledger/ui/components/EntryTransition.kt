package com.aditya.houseledger.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/** The scopes a list row and the detail screen share so the row grows into the detail. Absent when motion is reduced. */
@OptIn(ExperimentalSharedTransitionApi::class)
class EntryTransition(val scope: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

val LocalEntryTransition = compositionLocalOf<EntryTransition?> { null }

/** Marks an element as the shared bounds of entry [id]. Does nothing outside a transition, or with reduced motion. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.entrySharedBounds(id: String): Modifier {
    val transition = LocalEntryTransition.current ?: return this
    return with(transition.scope) { sharedBounds(rememberSharedContentState(key = "entry-$id"), transition.visibility) }
}
