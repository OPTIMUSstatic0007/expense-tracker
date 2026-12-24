package com.aditya.houseledger.household

/**
 * 48 hours, less ten minutes: the cloud refuses an invite that ends more than 48 hours after its own time, and phone
 * clocks run a little fast.
 */
const val INVITE_VALID_MS = (48 * 60 - 10) * 60_000L

/** Short codes people read out or type: no 0/O or 1/I. */
object InviteCodes {
    const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val LENGTH = 6

    /** [random] returns a number from 0 until its argument; the app passes a secure source. */
    fun generate(random: (Int) -> Int): String = buildString { repeat(LENGTH) { append(ALPHABET[random(ALPHABET.length)]) } }

    /** What was typed as a code, or null when it can't be one. Case, spaces and dashes don't matter. */
    fun normalise(input: String): String? {
        val code = input.filterNot { it.isWhitespace() || it == '-' }.uppercase()
        return code.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }
}
