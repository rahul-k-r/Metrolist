package com.metrolist.shared.api.musicvideo

import com.metrolist.shared.model.SongItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.abs
import kotlin.math.roundToLong

@Serializable
data class CounterpartSegment(
    val sourceStartMs: Long,
    val targetStartMs: Long,
    val durationMs: Long,
)

@Serializable
data class CounterpartPositionMap(
    val segments: List<CounterpartSegment>,
) {
    fun containsSourcePosition(positionMs: Long): Boolean {
        val position = positionMs.coerceAtLeast(0L)
        return segments.any { segment ->
            val offset = position - segment.sourceStartMs
            offset >= 0 && offset < segment.durationMs
        }
    }

    /**
     * Outside the segments it interpolates, so lyric lines keep their spacing instead of piling onto a segment edge.
     * A source position in several segments (a repeated section) takes the one nearest the proportional position.
     */
    fun mappedPosition(
        positionMs: Long,
        sourceDurationMs: Long? = null,
        targetDurationMs: Long? = null,
    ): Long? {
        if (segments.isEmpty()) return null
        val position = positionMs.coerceAtLeast(0L)
        val covering = segments.filter { position - it.sourceStartMs in 0 until it.durationMs }
        if (covering.isNotEmpty()) {
            val nearHint =
                if (sourceDurationMs != null && targetDurationMs != null && sourceDurationMs > 0L) {
                    position.toDouble() / sourceDurationMs * targetDurationMs
                } else {
                    null
                }
            val segment =
                if (nearHint == null) {
                    covering.first()
                } else {
                    covering.minBy { abs(it.targetStartMs + (position - it.sourceStartMs) - nearHint) }
                }
            return segment.targetStartMs + (position - segment.sourceStartMs)
        }
        val previous = segments.filter { it.sourceStartMs + it.durationMs <= position }.maxByOrNull { it.sourceStartMs + it.durationMs }
        val next = segments.filter { it.sourceStartMs > position }.minByOrNull { it.sourceStartMs }
        val x0 = previous?.let { it.sourceStartMs + it.durationMs } ?: 0L
        val y0 = previous?.let { it.targetStartMs + it.durationMs } ?: 0L
        val (x1, y1) =
            when {
                next != null -> next.sourceStartMs to next.targetStartMs

                sourceDurationMs != null && targetDurationMs != null && sourceDurationMs > x0 -> sourceDurationMs to targetDurationMs

                // Past the last segment with unknown durations: keep its offset.
                else -> return (y0 + (position - x0)).coerceAtLeast(0L)
            }
        if (x1 <= x0) return y0.coerceAtLeast(0L)
        return (y0 + (position - x0).toDouble() / (x1 - x0) * (y1 - y0)).roundToLong().coerceAtLeast(0L)
    }

    fun mapPosition(
        positionMs: Long,
        sourceDurationMs: Long? = null,
        targetDurationMs: Long? = null,
    ): Long = mappedPosition(positionMs, sourceDurationMs, targetDurationMs) ?: positionMs.coerceAtLeast(0L)

    fun reversed(): CounterpartPositionMap =
        CounterpartPositionMap(
            segments
                .map { CounterpartSegment(it.targetStartMs, it.sourceStartMs, it.durationMs) }
                .sortedBy(CounterpartSegment::sourceStartMs),
        )
}

data class MusicVideoCounterpart(
    val sourceVideoId: String,
    val targetVideoId: String,
    val targetMusicVideoType: String? = null,
    val positionMap: CounterpartPositionMap?,
    val targetSong: SongItem? = null,
)

enum class CounterpartResolutionSource(
    val displayName: String,
) {
    AUTHORITATIVE("Authoritative (/next)"),
    ALBUM_RELEASE("Album Release"),
    HEURISTIC("Heuristic Search"),
}

fun parseMusicVideoCounterpart(
    response: JsonObject,
    sourceVideoId: String,
    parseSong: (JsonObject) -> SongItem? = { null },
): MusicVideoCounterpart? {
    for (wrapper in response.findObjects("playlistPanelVideoWrapperRenderer")) {
        val primaryHolder = wrapper["primaryRenderer"] as? JsonObject ?: continue
        val primaryId = primaryHolder.panelVideoId() ?: continue
        val counterparts = wrapper["counterpart"] as? JsonArray ?: continue
        for (entry in counterparts) {
            val counterpart = entry as? JsonObject ?: continue
            val counterpartHolder = counterpart["counterpartRenderer"] as? JsonObject ?: continue
            val counterpartId = counterpartHolder.panelVideoId() ?: continue
            val forward = sourceVideoId == primaryId
            if (!forward && sourceVideoId != counterpartId) continue
            val targetId = if (forward) counterpartId else primaryId
            if (targetId == sourceVideoId) continue
            val segments = counterpart.parseSegments(forward)
            val targetHolder = if (forward) counterpartHolder else primaryHolder
            return MusicVideoCounterpart(
                sourceVideoId = sourceVideoId,
                targetVideoId = targetId,
                targetMusicVideoType = if (forward) counterpart.findMusicVideoType() else null,
                positionMap = segments.takeIf { it.isNotEmpty() }?.let(::CounterpartPositionMap),
                targetSong = parseSong(targetHolder)?.takeIf { it.id == targetId },
            )
        }
    }
    return null
}

fun parseAllMusicVideoCounterparts(
    response: JsonObject,
    parseSong: (JsonObject) -> SongItem? = { null },
): List<MusicVideoCounterpart> {
    val result = mutableListOf<MusicVideoCounterpart>()
    val seenSources = mutableSetOf<String>()
    for (wrapper in response.findObjects("playlistPanelVideoWrapperRenderer")) {
        val primaryHolder = wrapper["primaryRenderer"] as? JsonObject ?: continue
        val primaryId = primaryHolder.panelVideoId() ?: continue
        val counterparts = wrapper["counterpart"] as? JsonArray ?: continue
        for (entry in counterparts) {
            val counterpart = entry as? JsonObject ?: continue
            val counterpartHolder = counterpart["counterpartRenderer"] as? JsonObject ?: continue
            val counterpartId = counterpartHolder.panelVideoId() ?: continue
            if (counterpartId == primaryId) continue
            if (seenSources.add(primaryId)) {
                val forwardSegments = counterpart.parseSegments(forward = true)
                result +=
                    MusicVideoCounterpart(
                        sourceVideoId = primaryId,
                        targetVideoId = counterpartId,
                        targetMusicVideoType = counterpart.findMusicVideoType(),
                        positionMap = forwardSegments.takeIf { it.isNotEmpty() }?.let(::CounterpartPositionMap),
                        targetSong = parseSong(counterpartHolder)?.takeIf { it.id == counterpartId },
                    )
            }
            if (seenSources.add(counterpartId)) {
                val reverseSegments = counterpart.parseSegments(forward = false)
                result +=
                    MusicVideoCounterpart(
                        sourceVideoId = counterpartId,
                        targetVideoId = primaryId,
                        targetMusicVideoType = null,
                        positionMap = reverseSegments.takeIf { it.isNotEmpty() }?.let(::CounterpartPositionMap),
                        targetSong = parseSong(primaryHolder)?.takeIf { it.id == primaryId },
                    )
            }
        }
    }
    return result
}

private fun JsonObject.panelVideoId(): String? =
    (this["playlistPanelVideoRenderer"] as? JsonObject)
        ?.get("videoId")
        ?.jsonPrimitive
        ?.contentOrNull
        ?.takeIf { it.isNotBlank() }

private fun JsonObject.parseSegments(forward: Boolean): List<CounterpartSegment> =
    (this["segmentMap"] as? JsonObject)
        ?.get("segment")
        ?.let { it as? JsonArray }
        .orEmpty()
        .mapNotNull { element ->
            val segment = element as? JsonObject ?: return@mapNotNull null
            val primary = segment["primaryVideoStartTimeMilliseconds"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val counterpart = segment["counterpartVideoStartTimeMilliseconds"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val duration = segment["durationMilliseconds"]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0L } ?: return@mapNotNull null
            CounterpartSegment(
                sourceStartMs = if (forward) primary else counterpart,
                targetStartMs = if (forward) counterpart else primary,
                durationMs = duration,
            )
        }.sortedBy(CounterpartSegment::sourceStartMs)

private fun JsonElement.findObjects(key: String): Sequence<JsonObject> =
    sequence {
        when (this@findObjects) {
            is JsonObject -> {
                (this@findObjects[key] as? JsonObject)?.let { yield(it) }
                this@findObjects.values.forEach { yieldAll(it.findObjects(key)) }
            }

            is JsonArray -> {
                this@findObjects.forEach { yieldAll(it.findObjects(key)) }
            }

            else -> {
                return@sequence
            }
        }
    }

private fun JsonObject.findMusicVideoType(): String? = findStringValue(this, "musicVideoType")

private fun findStringValue(
    element: JsonElement,
    key: String,
): String? =
    when (element) {
        is JsonObject -> {
            (element[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: element.values.firstNotNullOfOrNull { findStringValue(it, key) }
        }

        is JsonArray -> {
            element.firstNotNullOfOrNull { findStringValue(it, key) }
        }

        else -> {
            null
        }
    }
