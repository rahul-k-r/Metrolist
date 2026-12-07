package com.metrolist.desktop.youtube

import com.metrolist.desktop.utils.AppLogger
import com.metrolist.desktop.utils.prepareDesktopWebViewDataDirectory
import com.metrolist.shared.youtube.playback.PAGE_BOUND_PO_TOKEN_USER_AGENT
import com.metrolist.shared.youtube.playback.PAGE_BOUND_TOKEN_SCRIPT
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import io.github.kdroidfilter.webview.wry.JavaScriptCallback
import io.github.kdroidfilter.webview.wry.Rgba
import io.github.kdroidfilter.webview.wry.createWebview
import io.github.kdroidfilter.webview.wry.destroyWebview
import io.github.kdroidfilter.webview.wry.evaluateJavascript
import io.github.kdroidfilter.webview.wry.getUrl
import io.github.kdroidfilter.webview.wry.loadUrl
import io.github.kdroidfilter.webview.wry.pumpWindowsEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import java.awt.EventQueue
import javax.swing.Timer
import kotlin.time.Duration.Companion.milliseconds
import io.github.kdroidfilter.webview.wry.isLoading as wryIsLoading

internal interface PageBoundWebView : PageBoundScriptTarget {
    val requestedUrl: String

    fun load(url: String)

    fun isLoading(): Boolean

    fun currentUrl(): String

    fun close()
}

/**
 * Drives the page-bound token WebView on Windows for as long as the caller's coroutine runs.
 *
 * The WebView lives in a never-shown top-level window created on the EDT, the thread wry creates and services it on.
 * Embedding it in an AWT window instead parents an EDT-owned HWND under a toolkit-owned one: the toolkit thread then
 * sends it synchronous focus, IME and DPI messages while the EDT can be blocked waiting on the toolkit, which hangs
 * the whole UI. Wry keeps the WebView marked visible, so the page is not throttled.
 */
internal suspend fun runWindowsPageBoundTokenHost(
    runtime: DesktopPageBoundTokenRuntime,
    createView: (url: String) -> PageBoundWebView = { url ->
        WindowsPageBoundWebView.create(url, prepareDesktopWebViewDataDirectory().absolutePath)
    },
) {
    var view: PageBoundWebView? = null
    try {
        combine(runtime.hostRequested, runtime.session, runtime.requested) { hostRequested, session, requested ->
            Triple(hostRequested, session, requested)
        }.distinctUntilChanged().collectLatest { (hostRequested, session, requested) ->
            if (!hostRequested || !runtime.available) return@collectLatest
            val url = runtime.pageUrl
            try {
                val active = view ?: createView(url).also { view = it }
                if (active.requestedUrl != url) active.load(url)
                // An idle host only unloads the page; nothing waits on about:blank.
                if (!requested) return@collectLatest
                while (active.isLoading() || active.currentUrl() != url) delay(LOAD_POLL_INTERVAL)
                runtime.attach(session, active, url)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AppLogger.warning("WebView", "Page-bound token WebView failed", error)
                runtime.failInitialization(error)
            }
        }
    } finally {
        runtime.detach()
        view?.close()
    }
}

private val LOAD_POLL_INTERVAL = 25.milliseconds

internal class WindowsPageBoundWebView private constructor(
    private val window: HWND,
    private val pump: Timer,
    private val id: ULong,
    initialUrl: String,
) : PageBoundWebView {
    override var requestedUrl: String = initialUrl
        private set

    override fun load(url: String) {
        loadUrl(id, url)
        requestedUrl = url
    }

    override fun isLoading(): Boolean = wryIsLoading(id)

    override fun currentUrl(): String = getUrl(id)

    override fun evaluateJavaScript(
        script: String,
        callback: (String) -> Unit,
    ) {
        evaluateJavascript(
            id,
            script,
            object : JavaScriptCallback {
                override fun onResult(result: String) = callback(result)
            },
        )
    }

    override fun close() {
        pump.stop()
        runCatching { destroyWebview(id) }
        User32.INSTANCE.DestroyWindow(window)
    }

    companion object {
        private const val WINDOW_CLASS = "MetrolistPageBoundTokenHost"
        private const val WS_POPUP = 0x80000000.toInt()
        private const val WS_EX_TOOLWINDOW = 0x00000080
        private const val WS_EX_NOACTIVATE = 0x08000000

        // Same cadence wry's own panel uses to service the EDT's Win32 queue.
        private const val PUMP_INTERVAL_MS = 16

        // Held for the process lifetime: the registered class keeps calling it.
        private val windowProcedure =
            WinUser.WindowProc { hwnd, message, wParam, lParam ->
                User32.INSTANCE.DefWindowProc(hwnd, message, wParam, lParam)
            }
        private val windowClass by lazy {
            WinUser
                .WNDCLASSEX()
                .apply {
                    hInstance = Kernel32.INSTANCE.GetModuleHandle(null)
                    lpfnWndProc = windowProcedure
                    lpszClassName = WINDOW_CLASS
                }.also { User32.INSTANCE.RegisterClassEx(it) }
        }

        fun create(
            url: String,
            dataDirectory: String,
        ): WindowsPageBoundWebView {
            // wry binds a WebView to its creating thread and is serviced by the EDT pump below.
            check(EventQueue.isDispatchThread()) { "Page-bound token WebView must be created on the EDT" }
            val window =
                checkNotNull(
                    User32.INSTANCE.CreateWindowEx(
                        WS_EX_TOOLWINDOW or WS_EX_NOACTIVATE,
                        windowClass.lpszClassName,
                        WINDOW_CLASS,
                        WS_POPUP,
                        -32000,
                        -32000,
                        1,
                        1,
                        null,
                        null,
                        windowClass.hInstance,
                        null,
                    ),
                ) { "CreateWindowEx failed: ${Kernel32.INSTANCE.GetLastError()}" }
            val pump = Timer(PUMP_INTERVAL_MS) { pumpWindowsEvents() }.apply { start() }
            return try {
                val id =
                    createWebview(
                        parentHandle = Pointer.nativeValue(window.pointer).toULong(),
                        width = 1,
                        height = 1,
                        url = url,
                        userAgent = PAGE_BOUND_PO_TOKEN_USER_AGENT,
                        dataDirectory = dataDirectory,
                        zoom = false,
                        transparent = false,
                        backgroundColor = Rgba(0u, 0u, 0u, 0u),
                        initScript = PAGE_BOUND_TOKEN_SCRIPT,
                        clipboard = false,
                        devTools = false,
                        navigationGestures = false,
                        incognito = true,
                        autoplay = false,
                        focused = false,
                        navHandler = null,
                    )
                WindowsPageBoundWebView(window, pump, id, url)
            } catch (error: Throwable) {
                pump.stop()
                User32.INSTANCE.DestroyWindow(window)
                throw error
            }
        }
    }
}
