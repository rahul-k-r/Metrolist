package com.metrolist.desktop.state.playback

// The queue lock deliberately plays no part: as on Android it stops swiping and reordering, not menu removal.
internal fun canRemoveQueueEntry(
    index: Int,
    currentIndex: Int,
    isGuest: Boolean,
): Boolean = !isGuest && index > currentIndex
