package com.aditya.houseledger.sync

/** Household answers from the cloud that the app reacts to; anything else stays the exception it was. */
sealed class CloudError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The signed-in user was removed from this household (or it is gone). Never thrown for a mere lost connection. */
    class NotAMember : CloudError("not a member of this household")
    class InviteExpired : CloudError("the invite code has expired")
    class InviteNotFound : CloudError("no such invite code")
    class Other(cause: Throwable) : CloudError(cause.message ?: "cloud error", cause)
}
