package com.metrolist.desktop.window.jna

import com.metrolist.desktop.utils.AppLogger
import com.metrolist.desktop.window.findSkiaLayer
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.GDI32
import com.sun.jna.platform.win32.WinDef.HBRUSH
import com.sun.jna.platform.win32.WinDef.HDC
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.W32APIOptions
import java.awt.Color
import java.awt.Component
import java.awt.Window
import java.util.WeakHashMap

/**
 * Fills the frame and the Skia canvas with the theme background whenever Windows erases them. Until Skia presents a
 * frame at the new size (startup, resize, DPI change), Windows shows whatever the window erased to, which is white by
 * default. Also marks the window dark so the Mica backdrop under the transparent Skia layer is not drawn light.
 */
internal object WindowsBackgroundEraser {
    private const val WM_ERASEBKGND = 0x0014
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20

    // EDT only. Keeps each JNA callback reachable for as long as its component lives; a collected callback crashes.
    private val procedures = WeakHashMap<Component, Procedure>()
    private val darkModes = WeakHashMap<Window, Boolean>()

    fun apply(
        window: Window,
        color: Color,
    ) {
        val colorRef = color.red or (color.green shl 8) or (color.blue shl 16)
        for (component in listOfNotNull(window, window.findSkiaLayer()?.canvas)) {
            if (!component.isDisplayable) continue
            val procedure =
                procedures.getOrPut(component) {
                    Procedure(HWND(Native.getComponentPointer(component))).also {
                        AppLogger.info("WindowsWindow", "Background eraser installed on ${component.javaClass.simpleName}")
                    }
                }
            procedure.colorRef = colorRef
        }
        val dark = (color.red * 299 + color.green * 587 + color.blue * 114) / 1000 < 128
        if (window.isDisplayable && darkModes[window] != dark) {
            darkModes[window] = dark
            setDarkMode(HWND(Native.getComponentPointer(window)), dark)
        }
    }

    private fun setDarkMode(
        hwnd: HWND,
        dark: Boolean,
    ) {
        runCatching {
            NativeLibrary
                .getInstance("dwmapi")
                .getFunction("DwmSetWindowAttribute")
                .invoke(
                    WinNT.HRESULT::class.java,
                    arrayOf(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, IntByReference(if (dark) 1 else 0), 4),
                )
        }.onFailure { AppLogger.warning("WindowsWindow", "Could not set immersive dark mode", it) }
    }

    private class Procedure(
        hwnd: HWND,
    ) : WindowProcedure {
        @Volatile
        var colorRef = 0

        // Only touched on the window's message thread.
        private var brush: HBRUSH? = null
        private var brushColor = -1
        private val previous: LONG_PTR = User32Extend.instance?.setWindowLong(hwnd, WinUser.GWL_WNDPROC, this) ?: LONG_PTR(-1)

        override fun callback(
            hWnd: HWND,
            uMsg: Int,
            wParam: WPARAM,
            lParam: LPARAM,
        ): LRESULT {
            if (uMsg == WM_ERASEBKGND && fill(hWnd, HDC(Pointer(wParam.toLong())))) return LRESULT(1)
            return User32Extend.instance?.CallWindowProc(previous, hWnd, uMsg, wParam, lParam) ?: LRESULT(0)
        }

        private fun fill(
            hWnd: HWND,
            hdc: HDC,
        ): Boolean {
            val user32 = User32Extend.instance ?: return false
            val color = colorRef
            if (brush == null || brushColor != color) {
                brush?.let { GDI32.INSTANCE.DeleteObject(it) }
                brush = Gdi32Extend.instance?.CreateSolidBrush(color)
                brushColor = color
            }
            val currentBrush = brush ?: return false
            val rect = RECT()
            if (!user32.GetClientRect(hWnd, rect)) return false
            return user32.FillRect(hdc, rect, currentBrush) != 0
        }
    }
}

@Suppress("FunctionName")
internal interface Gdi32Extend : GDI32 {
    fun CreateSolidBrush(color: Int): HBRUSH?

    companion object {
        val instance: Gdi32Extend? by lazy {
            runCatching { Native.load("gdi32", Gdi32Extend::class.java, W32APIOptions.DEFAULT_OPTIONS) }.getOrNull()
        }
    }
}
