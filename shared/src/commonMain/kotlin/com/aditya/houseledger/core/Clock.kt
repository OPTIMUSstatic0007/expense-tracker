@file:OptIn(ExperimentalUuidApi::class, ExperimentalTime::class)

package com.aditya.houseledger.core

import kotlin.time.ExperimentalTime
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

interface Clock {
    fun nowMs(): Long
}

object SystemClock : Clock {
    override fun nowMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
}

interface IdGenerator {
    fun newId(): String
}

object UuidGenerator : IdGenerator {
    override fun newId(): String = Uuid.random().toString()
}

interface CurrentUser {
    val uid: String
    val displayName: String
}
