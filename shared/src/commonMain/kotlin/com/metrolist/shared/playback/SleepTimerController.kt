package com.metrolist.shared.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

data class SleepTimerState(
    val isActive: Boolean = false,
    val remainingMs: Long? = null,
    val totalDurationMs: Long? = null,
    val stopAfterCurrentSong: Boolean = false,
    val fadeOut: Boolean = false,
    val finishCurrentSong: Boolean = false,
    val isFadeOutAvailable: Boolean = true,
    val stopAtEndOfPlaylist: Boolean = false,
)

/**
 * True while the current song is the last one the user queued: only autoplay recommendations, if anything, follow it.
 * Songs added during playback move the end, so the timer always stops after the queue the user built.
 * A playlist with unloaded pages has not reached its end yet.
 */
fun MusicQueueState.isAtPlaylistEnd(): Boolean =
    !hasQueueContinuation &&
        currentIndex in entries.indices &&
        entries.subList(currentIndex + 1, entries.size).all { it.song.queueSourceTitle.isRecommendationGeneratedQueueSource() }

interface SleepTimerPlayer {
    val isAvailable: Boolean
    val currentPositionMs: Long
    val durationMs: Long
    val playbackProgress: Flow<Pair<Long, Long>>
    val queueState: Flow<MusicQueueState>
    var pauseAtEndOfMediaItems: Boolean

    fun pause()

    fun cancelCrossfadeTransition()

    fun setSleepTimerGain(gain: Float)
}

private val monotonicTimeSource = TimeSource.Monotonic
private val monotonicStartMark = monotonicTimeSource.markNow()
private val defaultElapsedRealtimeMs: () -> Long = {
    monotonicStartMark.elapsedNow().inWholeMilliseconds
}

open class SleepTimerController(
    private val scope: CoroutineScope,
    private val player: SleepTimerPlayer,
    private val elapsedRealtimeMs: () -> Long = defaultElapsedRealtimeMs,
    private val updateIntervalMs: Long = 500L,
    private val onTimerChanged: () -> Unit = {},
) {
    companion object {
        private const val FADE_DURATION_MS = 60_000L
    }

    private var timerJob: Job? = null
    private var playlistJob: Job? = null
    private var deadlineMs: Long? = null
    private var appliedGain = 1f
    private var fadeDurationMs: Long? = null
    private val _state = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    /** The shown timer runs on another device, so it never pauses or fades this player. */
    var isMirroring = false
        private set

    val isStopAfterCurrentSong: Boolean
        get() = _state.value.stopAfterCurrentSong && !isMirroring

    /** Unobserved, [state] only refreshes the remaining time at fade boundaries. */
    fun currentState(): SleepTimerState {
        val state = _state.value
        val deadline = deadlineMs ?: return state
        return state.copy(remainingMs = (deadline - elapsedRealtimeMs()).coerceAtLeast(0L))
    }

    fun setFadeOutAvailable(available: Boolean) {
        _state.value = _state.value.copy(isFadeOutAvailable = available, fadeOut = _state.value.fadeOut && available)
        if (!available) applyGain(1f)
    }

    fun start(
        durationMs: Long,
        fadeOut: Boolean,
        finishCurrentSong: Boolean = false,
    ) {
        if (durationMs <= 0L) return
        cancel()
        val deadline = elapsedRealtimeMs() + durationMs
        deadlineMs = deadline
        fadeDurationMs = minOf(FADE_DURATION_MS, durationMs)
        val effectiveFadeOut = fadeOut && _state.value.isFadeOutAvailable
        _state.value =
            SleepTimerState(
                true,
                durationMs,
                durationMs,
                fadeOut = effectiveFadeOut,
                finishCurrentSong = finishCurrentSong,
                isFadeOutAvailable = _state.value.isFadeOutAvailable,
            )
        onTimerChanged()
        timerJob =
            scope.launch {
                countDown(deadline, fade = effectiveFadeOut && !finishCurrentSong) { remainingMs -> if (!finishCurrentSong) updateFade(remainingMs) }
                if (finishCurrentSong) {
                    stopAfterCurrentSong(effectiveFadeOut)
                } else {
                    player.pause()
                    finish()
                }
            }
    }

    fun mirror(remote: SleepTimerState?) {
        cancel(notify = false)
        if (remote == null || !remote.isActive) return
        isMirroring = true
        _state.value = remote.copy(isFadeOutAvailable = _state.value.isFadeOutAvailable)
        timerJob =
            scope.launch {
                if (remote.stopAfterCurrentSong) {
                    player.playbackProgress.collect { (position, duration) ->
                        _state.value = _state.value.copy(remainingMs = if (duration > 0L) (duration - position).coerceAtLeast(0L) else null)
                    }
                } else if (remote.remainingMs != null) {
                    // Expiry is the playing device's to act on; its next state replaces this one.
                    countDown(elapsedRealtimeMs() + remote.remainingMs, fade = false) {}
                }
            }
    }

    private suspend fun countDown(
        deadline: Long,
        fade: Boolean,
        onTick: (Long) -> Unit,
    ) {
        while (true) {
            // Throws once cancelled, so a cancelled timer never falls through to its expiry action.
            currentCoroutineContext().ensureActive()
            val remainingMs = (deadline - elapsedRealtimeMs()).coerceAtLeast(0L)
            _state.value = _state.value.copy(remainingMs = remainingMs)
            onTick(remainingMs)
            if (remainingMs == 0L) return
            val subscribers = _state.subscriptionCount.value
            val untilFade = if (fade) (remainingMs - FADE_DURATION_MS).coerceAtLeast(0L) else remainingMs
            val waitMs = if (subscribers > 0 || untilFade == 0L) updateIntervalMs.coerceAtMost(remainingMs) else untilFade
            withTimeoutOrNull(waitMs) { _state.subscriptionCount.first { it != subscribers } }
        }
    }

    fun stopAtEndOfPlaylist(fadeOut: Boolean) {
        cancel()
        if (!player.isAvailable) return
        waitForPlaylistEnd(fadeOut)
        playlistJob =
            scope.launch {
                // Songs added or removed while waiting or on the last song move the end, so arm and disarm as the queue changes.
                var armed: Boolean? = null
                var previousKey: Long? = null
                player.queueState.collect { queue ->
                    val key = queue.entries.getOrNull(queue.currentIndex)?.key
                    val atEnd = queue.isAtPlaylistEnd()
                    if (atEnd != armed) {
                        if (atEnd) {
                            // Promotion to the last song may happen mid-crossfade into it, which must finish.
                            armStopAfterCurrentSong(
                                fadeOut,
                                stopAtEndOfPlaylist = true,
                                cancelTransition = armed == null || key == previousKey,
                            )
                        } else {
                            waitForPlaylistEnd(fadeOut)
                        }
                        armed = atEnd
                    }
                    previousKey = key
                }
            }
    }

    private fun waitForPlaylistEnd(fadeOut: Boolean) {
        resetTimer()
        _state.value =
            SleepTimerState(
                isActive = true,
                fadeOut = fadeOut && _state.value.isFadeOutAvailable,
                isFadeOutAvailable = _state.value.isFadeOutAvailable,
                stopAtEndOfPlaylist = true,
            )
        onTimerChanged()
    }

    fun stopAfterCurrentSong(fadeOut: Boolean) {
        cancel()
        armStopAfterCurrentSong(fadeOut, stopAtEndOfPlaylist = false, cancelTransition = true)
    }

    private fun armStopAfterCurrentSong(
        fadeOut: Boolean,
        stopAtEndOfPlaylist: Boolean,
        cancelTransition: Boolean,
    ) {
        resetTimer()
        // Without a cancel, isStopAfterCurrentSong still blocks preparing the song after this one.
        if (cancelTransition) player.cancelCrossfadeTransition()
        if (!player.isAvailable) return
        val remainingMs = currentTrackRemainingMs()
        fadeDurationMs = remainingMs?.coerceIn(1L, FADE_DURATION_MS)
        player.pauseAtEndOfMediaItems = true
        _state.value =
            SleepTimerState(
                true,
                remainingMs,
                remainingMs,
                true,
                fadeOut && _state.value.isFadeOutAvailable,
                isFadeOutAvailable = _state.value.isFadeOutAvailable,
                stopAtEndOfPlaylist = stopAtEndOfPlaylist,
            )
        onTimerChanged()
        timerJob =
            scope.launch {
                player.playbackProgress.collect { (position, duration) ->
                    val remaining = if (duration > 0L) (duration - position).coerceAtLeast(0L) else null
                    _state.value = _state.value.copy(remainingMs = remaining)
                    updateFade(remaining)
                }
            }
    }

    fun cancel() = cancel(notify = true)

    private fun cancel(notify: Boolean) {
        val hadOwnTimer = _state.value.isActive && !isMirroring
        playlistJob?.cancel()
        playlistJob = null
        resetTimer()
        isMirroring = false
        _state.value = SleepTimerState(isFadeOutAvailable = _state.value.isFadeOutAvailable)
        if (notify && hadOwnTimer) onTimerChanged()
    }

    fun onEndOfMediaItem() {
        if (!isStopAfterCurrentSong) return
        player.pause()
        finish()
    }

    fun onDestroy() {
        cancel()
    }

    private fun finish() {
        playlistJob?.cancel()
        playlistJob = null
        resetTimer()
        _state.value = SleepTimerState(isFadeOutAvailable = _state.value.isFadeOutAvailable)
        onTimerChanged()
    }

    private fun resetTimer() {
        timerJob?.cancel()
        timerJob = null
        deadlineMs = null
        player.pauseAtEndOfMediaItems = false
        appliedGain = 1f
        fadeDurationMs = null
        player.setSleepTimerGain(1f)
    }

    private fun currentTrackRemainingMs(): Long? {
        if (player.durationMs <= 0L) return null
        return (player.durationMs - player.currentPositionMs).coerceAtLeast(0L)
    }

    private fun applyGain(gain: Float) {
        if (appliedGain == gain) return
        appliedGain = gain
        player.setSleepTimerGain(gain)
    }

    private fun updateFade(remainingMs: Long?) {
        if (fadeDurationMs == null && remainingMs != null) fadeDurationMs = remainingMs.coerceIn(1L, FADE_DURATION_MS)
        val fadeDuration = fadeDurationMs ?: FADE_DURATION_MS
        val gain =
            if (_state.value.fadeOut && remainingMs != null && remainingMs <= fadeDuration) {
                remainingMs.toFloat() / fadeDuration
            } else {
                1f
            }
        applyGain(gain)
    }
}
