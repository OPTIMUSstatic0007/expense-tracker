package com.aditya.houseledger.update

object Versions {
    /** Compares `major.minor.patch`, with or without a leading `v`. A pre-release (`-beta1`, `-dev`) comes before the same version without one. */
    fun compare(a: String, b: String): Int = compareValuesBy(parse(a), parse(b), { it.major }, { it.minor }, { it.patch }, { it.final }, { it.pre })

    private class Parts(val major: Int, val minor: Int, val patch: Int, val final: Boolean, val pre: Int)

    private fun parse(text: String): Parts {
        val clean = text.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        val numbers = clean.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val suffix = clean.substringAfter('-', "")
        return Parts(
            numbers.getOrElse(0) { 0 }, numbers.getOrElse(1) { 0 }, numbers.getOrElse(2) { 0 },
            final = suffix.isEmpty(), pre = suffix.takeLastWhile { it in '0'..'9' }.toIntOrNull() ?: 0,
        )
    }
}
