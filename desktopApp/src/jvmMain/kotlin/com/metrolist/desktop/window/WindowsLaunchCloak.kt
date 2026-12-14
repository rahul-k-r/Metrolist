package com.metrolist.desktop.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.metrolist.desktop.utils.AppLogger
import com.metrolist.shared.utils.OsUtil
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Window

private const val DWMWA_CLOAK = 13

private const val MAX_CLOAK_MS = 1000L

private const val PRESENT_MS = 50L

/** Frames stall while a window is cloaked and startup waits for the first one, so the cloak must not outlast it. */
@Composable
internal fun WindowsLaunchCloak(
    window: Window?,
    firstFrame: Deferred<Unit>,
) {
    if (window == null || !OsUtil.isWindows) return
    val hwnd =
        remember(window) {
            runCatching {
                if (!window.isDisplayable) window.addNotify()
                HWND(Native.getComponentPointer(window)).takeIf { setCloaked(it, true) }
            }.onFailure { AppLogger.warning("WindowsWindow", "Launch cloak unavailable", it) }.getOrNull()
        } ?: return
    LaunchedEffect(hwnd) {
        withTimeoutOrNull(MAX_CLOAK_MS) { firstFrame.await() }
        delay(PRESENT_MS)
        setCloaked(hwnd, false)
    }
}

private fun setCloaked(
    hwnd: HWND,
    cloaked: Boolean,
): Boolean =
    runCatching {
        val result =
            NativeLibrary
                .getInstance("dwmapi")
                .getFunction("DwmSetWindowAttribute")
                .invoke(WinNT.HRESULT::class.java, arrayOf(hwnd, DWMWA_CLOAK, IntByReference(if (cloaked) 1 else 0), 4))
                as WinNT.HRESULT
        result.toInt() == 0
    }.getOrDefault(false)
