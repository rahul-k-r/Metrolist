package com.metrolist.shared.db

import com.metrolist.shared.settings.BlockedArtist
import com.metrolist.shared.settings.MarkKind
import com.metrolist.shared.settings.MarkedItem

internal class HistoryExcludedContent(
    val artists: List<BlockedArtist>,
    val songIds: Set<String>,
)

/** Marked items are excluded even for plays recorded before the mark; marks are inert unless incognito is enabled. */
internal fun historyExcludedContent(
    blockedArtists: List<BlockedArtist>,
    blockedSongIds: Set<String>,
    incognitoEnabled: Boolean,
    incognitoMarks: List<MarkedItem>,
    collectionSongIds: Set<String> = emptySet(),
): HistoryExcludedContent {
    if (!incognitoEnabled || incognitoMarks.isEmpty()) return HistoryExcludedContent(blockedArtists, blockedSongIds)
    val marked = incognitoMarks.filterNot { it.removed }
    val knownArtists = blockedArtists.mapTo(mutableSetOf()) { it.id }
    val artists =
        blockedArtists +
            marked
                .filter { it.kind == MarkKind.ARTIST && it.id !in knownArtists }
                .distinctBy { it.id }
                .map { BlockedArtist(it.id, it.title, it.thumbnail) }
    val songIds = blockedSongIds + marked.filter { it.kind == MarkKind.SONG }.map { it.id } + collectionSongIds
    return HistoryExcludedContent(artists, songIds)
}
