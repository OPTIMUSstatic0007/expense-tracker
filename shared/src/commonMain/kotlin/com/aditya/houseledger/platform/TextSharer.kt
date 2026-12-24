package com.aditya.houseledger.platform

import androidx.compose.runtime.staticCompositionLocalOf

/** Hands a text to another app the user picks (a chat, an email). */
fun interface TextSharer {
    fun share(text: String)
}

/** Null where sharing isn't offered. */
val LocalTextSharer = staticCompositionLocalOf<TextSharer?> { null }
