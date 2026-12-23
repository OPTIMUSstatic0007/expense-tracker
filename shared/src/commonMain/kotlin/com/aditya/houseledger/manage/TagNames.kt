package com.aditya.houseledger.manage

/** The one rule for tag names, used wherever a tag is created or looked up. */
object TagNames {
    private val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK)

    /**
     * Drops a leading #, lowercases, joins words with "-" and keeps letters of any script (with their vowel signs),
     * digits, "-" and "_". Null when nothing usable is left. A tag never contains a space, so "#a #b" is unambiguous.
     */
    fun normalise(raw: String): String? =
        raw.trim().trimStart('#').trim().lowercase()
            .replace(Regex("\\s+"), "-")
            .filter { it.isLetterOrDigit() || it.category in MARKS || it == '-' || it == '_' }
            .takeIf { name -> name.any { it.isLetterOrDigit() } }

    /** True when both names mean the same tag; also matches tags stored before names were tidied ("Goa trip"). */
    fun same(a: String, b: String): Boolean = a.equals(b, ignoreCase = true) || normalise(a)?.let { it == normalise(b) } == true
}
