package com.metrolist.desktop.utils

/** The canceller's result is not trusted: a started task rechecks under the lock that its click is still pending. */
internal class TrayClickGate(
    private val intervalMs: () -> Long,
    private val schedule: (delayMs: Long, task: () -> Unit) -> () -> Boolean,
    private val onSingle: () -> Unit,
    private val onDouble: () -> Unit,
) {
    private class Pending {
        var cancel: () -> Boolean = { false }
    }

    private var pending: Pending? = null

    @Synchronized
    fun click() {
        val previous = pending
        if (previous != null) {
            pending = null
            previous.cancel()
            onDouble()
            return
        }
        val click = Pending()
        pending = click
        click.cancel = schedule(intervalMs()) { runSingle(click) }
    }

    private fun runSingle(click: Pending) {
        synchronized(this) {
            if (pending !== click) return
            pending = null
        }
        onSingle()
    }
}
