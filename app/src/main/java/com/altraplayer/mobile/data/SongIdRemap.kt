package com.altraplayer.mobile.data

/**
 * Old MediaStore id -> new id, for songs that MediaStore re-indexed under a new id (a synced file
 * replaced in place, for example). Songs are recognised by file path: [stored] is the id/path
 * pairs remembered from earlier scans, [current] the ids/paths of this scan. A stored id that is
 * still in the scan is never moved, even if its path changed (MediaStore kept the id; the file moved).
 */
internal fun songIdRemap(stored: Map<Long, String>, current: Map<Long, String>): Map<Long, Long> {
    val idByPath = current.entries.associate { (id, path) -> path to id }
    return stored.mapNotNull { (oldId, path) ->
        if (oldId in current) return@mapNotNull null
        idByPath[path]?.takeIf { it != oldId }?.let { oldId to it }
    }.toMap()
}
