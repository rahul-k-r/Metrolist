package com.metrolist.shared.deviceconnect

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.MusicQueueSnapshot
import com.metrolist.shared.playback.SleepTimerState
import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
enum class DcRepeatMode { OFF, ALL, ONE }

@Serializable
enum class DcPlaybackAction {
    PLAY,
    PAUSE,
    SEEK,
    NEXT,
    PREVIOUS,
    SELECT,
    REPLACE_QUEUE,
    ADD,
    PLAY_NEXT,
    REMOVE,
    MOVE,
    REORDER,
    CLEAR,
    SHUFFLE,
    REPEAT,
    SPEED,
    PITCH,
    VOLUME,
    RESTORE_QUEUE,
    REPLACE_CURRENT,

    /** [DcPlaybackCommand.enabled] null toggles. */
    VIDEO_MODE,

    /** Needs [DeviceInfoPayload.supportsSleepTimer]. */
    SLEEP_TIMER,
}

/** Devices share no clock: [remainingMs] is valid when sent and each side re-anchors it on receipt. */
@Serializable
data class DcSleepTimer(
    val remainingMs: Long = 0L,
    val stopAfterCurrentSong: Boolean = false,
    val fadeOut: Boolean = false,
    val finishCurrentSong: Boolean = false,
) {
    internal fun afterElapsed(elapsedMs: Long): DcSleepTimer =
        if (stopAfterCurrentSong) this else copy(remainingMs = (remainingMs - elapsedMs).coerceAtLeast(0L))

    internal fun isValid(): Boolean = remainingMs in 0L..MAX_SLEEP_TIMER_MS && (stopAfterCurrentSong || remainingMs > 0L)
}

fun SleepTimerState.toDcSleepTimer(): DcSleepTimer? =
    if (isActive) DcSleepTimer(remainingMs ?: 0L, stopAfterCurrentSong, fadeOut, finishCurrentSong) else null

fun DcSleepTimer.toSleepTimerState(): SleepTimerState =
    SleepTimerState(
        isActive = true,
        remainingMs = remainingMs,
        totalDurationMs = remainingMs,
        stopAfterCurrentSong = stopAfterCurrentSong,
        fadeOut = fadeOut,
        finishCurrentSong = finishCurrentSong,
    )

internal fun DcSleepTimer?.sameTimerAs(other: DcSleepTimer?): Boolean {
    if (this == null || other == null) return this == other
    return stopAfterCurrentSong == other.stopAfterCurrentSong && fadeOut == other.fadeOut &&
        finishCurrentSong == other.finishCurrentSong &&
        (stopAfterCurrentSong || abs(remainingMs - other.remainingMs) <= SLEEP_TIMER_DRIFT_TOLERANCE_MS)
}

// The dialog offers less than 24 hours.
private const val MAX_SLEEP_TIMER_MS = 24L * 60 * 60 * 1_000
private const val SLEEP_TIMER_DRIFT_TOLERANCE_MS = 2_000L

@Serializable
data class DcPlaybackCommand(
    val action: DcPlaybackAction,
    val songs: List<SongItem> = emptyList(),
    val index: Int = -1,
    val toIndex: Int = -1,
    val positionMs: Long = 0L,
    val enabled: Boolean? = null,
    val preserveHistory: Boolean = true,
    val repeatMode: DcRepeatMode? = null,
    val speed: Float = 1f,
    val pitch: Float? = null,
    val title: String? = null,
    val finite: Boolean = true,
    val indices: Set<Int> = emptySet(),
    val queue: MusicQueueSnapshot? = null,
    val expectedTrackRevision: Long? = null,
    val order: List<Int> = emptyList(),
    val volume: Float? = null,
    val preserveCurrentTrack: Boolean = false,
    val explicitRadioQueue: Boolean = false,
    val startPlaying: Boolean? = null,
    val advanceCurrentToSuccessor: Boolean = false,
    val successorIndex: Int? = null,
    val recommendationsLocked: Boolean = false,
    val sleepTimer: DcSleepTimer? = null,
    val preventDuplicates: Boolean = false,
    val songsOnly: Boolean = false,
    val promoteSuggestion: Boolean = false,
    val preservePlaying: Boolean = false,
)

@Serializable
data class DcScrobbleSession(
    val songId: String,
    val startedAtTimestamp: Long,
    val accumulatedPlayedMs: Long,
    val completed: Boolean,
    val pending: Boolean,
)

@Serializable
data class DcLocalPlaybackState(
    val queue: MusicQueueSnapshot = MusicQueueSnapshot(),
    val title: String? = null,
    val repeatMode: DcRepeatMode = DcRepeatMode.OFF,
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1f,
    val pitch: Float? = null,
    val ready: Boolean = false,
    val finite: Boolean = true,
    val scrobbleSession: DcScrobbleSession? = null,
    val volume: Float = 1f,
    val explicitRadioQueue: Boolean = false,
    val recommendationsLocked: Boolean = false,
    /** The device's own timer even while following; the session tracks it apart from the canonical state. */
    val sleepTimer: DcSleepTimer? = null,
    val canExtendQueue: Boolean = false,
    val playbackError: DcSyncError? = null,
)

/** The target device's playback at one instant; [playback] position is valid at [anchorTimeMs] on the target's clock. */
@Serializable
data class DcPlaybackSnapshot(
    val sessionId: String,
    val revision: Long,
    val queueRevision: Long,
    val trackRevision: Long,
    val playback: DcLocalPlaybackState,
    val anchorTimeMs: Long = 0L,
    val queueStateId: String = "",
)

@Serializable
enum class DcSyncError {
    CONFLICT,
    UNSHAREABLE_QUEUE,
    NOT_ALLOWED,
    STALE_QUEUE,
    UNAVAILABLE,
    TOO_LARGE,
    INVALID_MESSAGE,
}

data class DcSyncState(
    val sessionId: String? = null,
    val targetId: String? = null,
    val controllerIds: Set<String> = emptySet(),
    val playbackAvailable: Boolean = false,
    val error: DcSyncError? = null,
)

interface DeviceConnectPlaybackPort {
    fun onRemoteSelection() = Unit

    fun onExplicitRadioRequest() = Unit

    val canStartDefaultPlayback: Boolean get() = true

    val canExtendFiniteQueue: Boolean get() = false

    suspend fun snapshot(): DcLocalPlaybackState

    suspend fun apply(
        snapshot: DcPlaybackSnapshot,
        positionMs: Long,
        shouldCommit: () -> Boolean,
    )

    suspend fun setControllerPlayback(
        playback: DcLocalPlaybackState?,
        provisional: Boolean = false,
    )

    suspend fun setPlaying(playing: Boolean)

    suspend fun seekTo(positionMs: Long)

    suspend fun setSpeed(speed: Float)

    suspend fun setVolume(volume: Float)

    suspend fun setAudioOutputEnabled(enabled: Boolean)

    suspend fun setVideoMode(enabled: Boolean?) = Unit

    suspend fun setSleepTimer(timer: DcSleepTimer?) = Unit

    /** Display only; the playing device runs the timer. */
    suspend fun showControllerSleepTimer(timer: DcSleepTimer?) = Unit

    /** Call [acceptCandidate] before consuming suggestions or changing the queue, then recheck [shouldCommit]. */
    suspend fun extendQueue(
        shouldCommit: () -> Boolean,
        acceptCandidate: (DcLocalPlaybackState) -> Boolean,
    ): DcLocalPlaybackState? = null

    suspend fun acknowledge(snapshot: DcPlaybackSnapshot) = Unit

    /** Ports with per-session state (desired playing, readiness) must seed it from [snapshot], or the target announces itself as paused. */
    suspend fun adoptLocalSession(snapshot: DcPlaybackSnapshot) = Unit

    fun setExternalReportingEnabled(
        enabled: Boolean,
        session: DcScrobbleSession?,
    ) = Unit
}

@Serializable
enum class DcSyncMessageType {
    ATTACH,

    TRANSFER,

    PULL,
    STATE,
    UPDATE,
    COMMAND,

    RELEASE,
    ERROR,
}

@Serializable
data class DcSyncMessage(
    val type: DcSyncMessageType,
    val sessionId: String? = null,
    val snapshot: DcPlaybackSnapshot? = null,
    val command: DcPlaybackCommand? = null,
    val revision: Long = 0L,
    val queueRevision: Long = 0L,
    val trackRevision: Long = 0L,
    val index: Int = -1,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playing: Boolean = false,
    val speed: Float = 1f,
    val pitch: Float? = null,
    val repeatMode: DcRepeatMode = DcRepeatMode.OFF,
    val seek: Boolean = false,
    val ready: Boolean = true,
    val scrobbleSession: DcScrobbleSession? = null,
    val volume: Float = 1f,
    val auto: Boolean = false,
    val pause: Boolean = false,
    val error: DcSyncError? = null,
    val queueStateId: String = "",
    val canExtendQueue: Boolean = false,
    val playbackError: DcSyncError? = null,
    val selectionRevision: Long = 0L,
)
