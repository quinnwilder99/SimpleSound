package com.simplesound.app.data

import com.simplesound.app.data.model.Track

/** What a user-requested re-scan changed; see [MusicRepository.rescanDeviceLibrary]. */
data class RescanSummary(
    val total: Int,
    val added: Int,
    val removed: Int,
    val renamed: Int,
)

internal fun summarizeRescan(
    before: List<Track>,
    after: List<Track>,
): RescanSummary {
    val old = before.associateBy { it.id }
    val kept = after.filter { it.id in old }
    return RescanSummary(
        total = after.size,
        added = after.size - kept.size,
        removed = before.size - kept.size,
        renamed = kept.count { it.title != old.getValue(it.id).title },
    )
}
