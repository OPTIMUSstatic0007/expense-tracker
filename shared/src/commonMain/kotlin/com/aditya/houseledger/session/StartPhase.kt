package com.aditya.houseledger.session

/** Where [SessionStarter] is in opening the signed-in account's database. Drives the root screen's gate. */
sealed interface StartPhase {
    data object SignedOut : StartPhase

    /** A user is signed in and the database is being opened. */
    data object Opening : StartPhase

    /** Opening the database failed for [uid]; nothing was created or deleted. The recovery screen takes over. */
    data class OpenFailed(val uid: String, val message: String) : StartPhase

    /** The session is open. Later failing steps (sync, import) only show up in [SessionStarter.lastError]. */
    data object Open : StartPhase
}
