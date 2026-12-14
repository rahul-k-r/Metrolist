package com.metrolist.desktop.window

import com.metrolist.shared.settings.FloatingLyricsShortcut
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.OsUtil

internal class GlobalHotkey(
    private val release: () -> Unit,
) : AutoCloseable {
    override fun close() = release()
}

/** Null where unsupported (native Wayland, other OSes) or when another program owns the combination. [onPressed] may run on any thread. */
internal fun registerGlobalHotkey(
    shortcut: FloatingLyricsShortcut,
    onPressed: () -> Unit,
): GlobalHotkey? =
    runCatching {
        when {
            OsUtil.isWindows -> registerWindowsHotkey(shortcut, onPressed)
            OsUtil.isMac -> registerMacHotkey(shortcut, onPressed)
            OsUtil.isLinux -> registerX11Hotkey(shortcut, onPressed)
            else -> null
        }
    }.onFailure { Logger.w("GlobalHotkey", "Could not register ${shortcut.format()}: ${it::class.simpleName}") }.getOrNull()
