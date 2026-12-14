package com.metrolist.shared.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.shared.model.SongItem
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import kotlin.time.Clock

enum class MarkKind { SONG, ARTIST, ALBUM, PLAYLIST }

/** An unmark stays as a [removed] tombstone so a device still holding the mark cannot bring it back. */
@Serializable
data class MarkedItem(
    val kind: MarkKind,
    val id: String,
    val title: String,
    val thumbnail: String? = null,
    val updatedAt: Long = 0L,
    val removed: Boolean = false,
)

internal const val MAX_REMOTE_MARKS = 5000
private const val MAX_FUTURE_SKEW_MS = 5L * 60 * 1000
private const val MAX_MARK_FIELD_LENGTH = 2048

/** A tie keeps the tombstone so devices converge. Remote entries are untrusted: bounded, and future timestamps clamped. */
fun mergeMarks(
    local: List<MarkedItem>,
    remote: List<MarkedItem>,
    now: Long = Clock.System.now().toEpochMilliseconds(),
): List<MarkedItem> {
    val merged = LinkedHashMap<Pair<MarkKind, String>, MarkedItem>()
    local.forEach { merged[it.kind to it.id] = it }
    remote
        .asSequence()
        .filter { it.id.isNotBlank() && it.id.length <= MAX_MARK_FIELD_LENGTH && it.title.length <= MAX_MARK_FIELD_LENGTH }
        .filter { (it.thumbnail?.length ?: 0) <= MAX_MARK_FIELD_LENGTH }
        .take(MAX_REMOTE_MARKS)
        .map { it.copy(updatedAt = it.updatedAt.coerceIn(0L, now + MAX_FUTURE_SKEW_MS)) }
        .forEach { incoming ->
            val key = incoming.kind to incoming.id
            val existing = merged[key]
            val wins =
                existing == null ||
                    incoming.updatedAt > existing.updatedAt ||
                    (incoming.updatedAt == existing.updatedAt && incoming.removed && !existing.removed)
            if (wins) merged[key] = incoming
        }
    return merged.values.toList()
}

/** A small set of user-marked items persisted as one JSON setting, so marks follow backups and need no DB migration. */
open class MarkRegistry(
    private val read: () -> String,
    private val write: (String) -> Unit,
    private val markArtists: Boolean,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val members: CollectionMembersStore? = null,
) {
    private class Parsed(
        val source: String,
        val all: List<MarkedItem>,
    ) {
        val items = all.filterNot { it.removed }
        val songIds = items.filter { it.kind == MarkKind.SONG }.mapTo(mutableSetOf()) { it.id }
        val artistIds = items.filter { it.kind == MarkKind.ARTIST }.mapTo(mutableSetOf()) { it.id }
        val albumIds = items.filter { it.kind == MarkKind.ALBUM }.mapTo(mutableSetOf()) { it.id }
        val playlistIds = items.filter { it.kind == MarkKind.PLAYLIST }.mapTo(mutableSetOf()) { it.id }
    }

    @Volatile
    private var cached: Parsed? = null

    private val _version = MutableStateFlow(0)

    val version: StateFlow<Int> = _version.asStateFlow()

    // Reentrant, and common to every target (@Synchronized is JVM-only and breaks the iOS build).
    private val lock = SynchronizedObject()

    private fun parsed(): Parsed =
        synchronized(lock) {
            val source = read()
            cached?.takeIf { it.source == source }?.let { return@synchronized it }
            val items =
                try {
                    json.decodeFromString<List<MarkedItem>>(source.ifBlank { "[]" })
                } catch (_: Exception) {
                    emptyList()
                }
            Parsed(source, items).also { cached = it }
        }

    fun items(): List<MarkedItem> = parsed().items

    fun entries(): List<MarkedItem> = parsed().all

    fun mergeFrom(remote: List<MarkedItem>): Boolean =
        synchronized(lock) {
            val current = entries()
            val merged = mergeMarks(current, remote, now())
            if (merged == current) return@synchronized false
            save(merged)
            true
        }

    fun isMarked(
        kind: MarkKind,
        id: String?,
    ): Boolean {
        if (id.isNullOrBlank()) return false
        val parsed = parsed()
        return id in
            when (kind) {
                MarkKind.SONG -> parsed.songIds
                MarkKind.ARTIST -> parsed.artistIds
                MarkKind.ALBUM -> parsed.albumIds
                MarkKind.PLAYLIST -> parsed.playlistIds
            }
    }

    fun matches(song: SongItem): Boolean = matches(song.id, song.artists.map { it.id })

    fun matches(
        songId: String,
        artistIds: Collection<String?>,
    ): Boolean {
        val parsed = parsed()
        if (songId in parsed.songIds) return true
        if (markArtists && artistIds.any { it != null && it in parsed.artistIds }) return true
        val store = members ?: return false
        if (parsed.albumIds.isEmpty() && parsed.playlistIds.isEmpty()) return false
        val keys =
            parsed.albumIds.map { store.key(MarkKind.ALBUM, it) } + parsed.playlistIds.map { store.key(MarkKind.PLAYLIST, it) }
        return store.contains(keys, songId)
    }

    fun collectionSongIds(): Set<String> {
        val store = members ?: return emptySet()
        val parsed = parsed()
        val keys =
            parsed.albumIds.map { store.key(MarkKind.ALBUM, it) } + parsed.playlistIds.map { store.key(MarkKind.PLAYLIST, it) }
        return store.songIds(keys)
    }

    fun mark(item: MarkedItem) {
        if (item.id.isBlank()) return
        synchronized(lock) {
            val stamped = item.copy(updatedAt = now(), removed = false)
            save(listOf(stamped) + entries().filterNot { it.kind == item.kind && it.id == item.id })
        }
    }

    fun unmark(
        kind: MarkKind,
        id: String,
    ) {
        synchronized(lock) {
            val existing = entries().firstOrNull { it.kind == kind && it.id == id && !it.removed } ?: return
            save(
                listOf(existing.copy(updatedAt = now(), removed = true)) +
                    entries().filterNot { it.kind == kind && it.id == id },
            )
        }
    }

    fun toggle(item: MarkedItem) {
        if (isMarked(item.kind, item.id)) unmark(item.kind, item.id) else mark(item)
    }

    private fun save(items: List<MarkedItem>) {
        val cutoff = now() - TOMBSTONE_TTL_MS
        write(json.encodeToString(items.filterNot { it.removed && it.updatedAt < cutoff }))
        _version.value++
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        const val TOMBSTONE_TTL_MS = 90L * 24 * 60 * 60 * 1000
    }
}

/** Inert unless incognito mode is enabled. */
object IncognitoMarks : MarkRegistry(
    read = { Settings.shared.incognitoMarksJson },
    write = { Settings.shared.incognitoMarksJson = it },
    markArtists = true,
    members = CollectionMarkMembers,
)

/** Adding a marked song to the queue by hand still includes it. */
object SkipMarks : MarkRegistry(
    read = { Settings.shared.skipMarksJson },
    write = { Settings.shared.skipMarksJson = it },
    markArtists = false,
    members = CollectionMarkMembers,
) {
    class Filtered(
        val songs: List<SongItem>,
        val startIndex: Int,
    )

    fun filterForQueue(
        songs: List<SongItem>,
        startIndex: Int = -1,
    ): Filtered {
        if (!Settings.shared.skipMarkingEnabled || items().isEmpty()) return Filtered(songs, startIndex)
        val kept = songs.filterIndexed { index, song -> index == startIndex || !matches(song) }
        // Playing a skip-marked album or playlist on purpose would otherwise queue nothing at all.
        if (kept.isEmpty()) return Filtered(songs, startIndex)
        val newStart = if (startIndex < 0) startIndex else songs.take(startIndex).count { !matches(it) }
        return Filtered(kept, newStart)
    }
}

/** Reads settings state so composables redraw. No skip mark is shown for queued songs: they were added by hand and will play. */
object SongMarkBadges {
    fun incognito(
        songId: String,
        artistIds: Collection<String?>,
    ): Boolean = Settings.shared.incognitoModeEnabled && IncognitoMarks.matches(songId, artistIds)

    fun incognito(song: SongItem): Boolean = incognito(song.id, song.artists.map { it.id })

    fun skipped(song: SongItem): Boolean = Settings.shared.skipMarkingEnabled && SkipMarks.matches(song)
}

object IncognitoPlayback {
    private var song by mutableStateOf<SongItem?>(null)

    fun onCurrentSongChanged(current: SongItem?) {
        song = current
    }

    fun hidesCurrent(settings: Settings): Boolean = settings.incognitoModeEnabled && song?.let(IncognitoMarks::matches) == true
}
