package com.altraplayer.mobile.data

/**
 * Normalized key for alphabetical sorting and A–Z indexing. A leading "The "
 * is dropped so "The Beatles" files under B — but "A " and "An " are kept, so
 * "A Perfect Circle" stays under A.
 */
fun String.sortKey(): String {
    val trimmed = trim()
    return if (trimmed.length > 4 && trimmed.regionMatches(0, "The ", 0, 4, ignoreCase = true)) {
        trimmed.substring(4).trim()
    } else {
        trimmed
    }
}

/**
 * Normalized identity key for an artist (or album) name, used to merge entries
 * that MediaStore split across different IDs despite identical tags. Collapses
 * surrounding/internal whitespace and case.
 */
fun String.nameKey(): String = trim().replace(Regex("\\s+"), " ").lowercase()
