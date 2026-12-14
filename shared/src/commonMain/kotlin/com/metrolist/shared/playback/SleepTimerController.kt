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
)

interface SleepTimerPlayer {
    val isAvailable: Boolean
    val currentPositionMs: Long
    val durationMs: Long
    val playbackProgress: Flow<Pair<Long, Long>>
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
    private var deadlineMs: Long? = null
    private var appliedGain = 1f
    private var fadeDurationMs: Long? = null
    private val _state = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    /** The shown timer runs on another device: it is counted down here but never pauses or fades this player. */
    var isMirroring = false
        private set

    val isStopAfterCurrentSong: Boolean
        get() = _state.value.stopAfterCurrentSong && !isMirroring

    /** [state] with a current remaining time: unobserved, [state] only refreshes it at fade boundaries. */
    fun currentState(): SleepTimerState {
        val state = _state.value
        val deadline = deadlineMs ?: return state
        return state.copy(remainingMs = (deadline - elapsedRealtimeMs()).coerceAtLeast(0L))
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
        _state.value = SleepTimerState(true, durationMs, durationMs, fadeOut = fadeOut, finishCurrentSong = finishCurrentSong)
        onTimerChanged()
        timerJob =
            scope.launch {
                countDown(deadline, fade = fadeOut && !finishCurrentSong) { remainingMs -> if (!finishCurrentSong) updateFade(remainingMs) }
                if (finishCurrentSong) {
                    stopAfterCurrentSong(fadeOut)
                } else {
                    player.pause()
                    finish()
                }
            }
    }

    /** Shows [remote], a timer running on the device that plays, in place of any timer here; null hides it. */
    fun mirror(remote: SleepTimerState?) {
        cancel(notify = false)
        if (remote == null || !remote.isActive) return
        isMirroring = true
        _state.value = remote
        timerJob =
            scope.launch {
                if (remote.stopAfterCurrentSong) {
                    player.playbackProgress.collect { (position, duration) ->
                        _state.value = _state.value.copy(remainingMs = if (duration > 0L) (duration - position).coerceAtLeast(0L) else null)
                    }
                } else {
                    // Expiry is the playing device's to act on; its next state replaces this one.
                    countDown(elapsedRealtimeMs() + (remote.remainingMs ?: 0L), fade = false) {}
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

    fun stopAfterCurrentSong(fadeOut: Boolean) {
        cancel()
        player.cancelCrossfadeTransition()
        if (!player.isAvailable) return
        val remainingMs = currentTrackRemainingMs()
        fadeDurationMs = remainingMs?.coerceIn(1L, FADE_DURATION_MS)
        player.pauseAtEndOfMediaItems = true
        _state.value = SleepTimerState(true, remainingMs, remainingMs, true, fadeOut)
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
        timerJob?.cancel()
        timerJob = null
        deadlineMs = null
        isMirroring = false
        player.pauseAtEndOfMediaItems = false
        appliedGain = 1f
        fadeDurationMs = null
        player.setSleepTimerGain(1f)
        _state.value = SleepTimerState()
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
        timerJob?.cancel()
        timerJob = null
        deadlineMs = null
        player.pauseAtEndOfMediaItems = false
        appliedGain = 1f
        fadeDurationMs = null
        player.setSleepTimerGain(1f)
        _state.value = SleepTimerState()
        onTimerChanged()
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
