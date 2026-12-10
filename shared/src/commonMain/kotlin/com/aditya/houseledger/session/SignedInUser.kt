package com.aditya.houseledger.session

import com.aditya.houseledger.core.CurrentUser

data class SignedInUser(
    override val uid: String,
    override val displayName: String,
    val email: String?,
) : CurrentUser
