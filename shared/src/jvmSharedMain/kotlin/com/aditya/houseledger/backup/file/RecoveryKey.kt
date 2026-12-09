package com.aditya.houseledger.backup.file

import java.security.SecureRandom

/** 24 characters of Crockford base32 (120 bits), shown as 6 groups of 4. */
object RecoveryKey {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val LENGTH = 24
    private val random = SecureRandom()

    fun generate(): String =
        (0 until LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }
            .chunked(4).joinToString("-") { it.joinToString("") }

    fun normalize(input: String): String =
        input.uppercase().filter { it != ' ' && it != '-' }
            .replace('O', '0').replace('I', '1').replace('L', '1')

    fun isValid(normalized: String): Boolean =
        normalized.length == LENGTH && normalized.all { it in ALPHABET }
}
