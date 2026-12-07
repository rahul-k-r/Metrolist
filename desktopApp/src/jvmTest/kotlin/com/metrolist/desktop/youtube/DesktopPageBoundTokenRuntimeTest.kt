package com.metrolist.desktop.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopPageBoundTokenRuntimeTest {
    @Test
    fun nativeCreationFailureReleasesWaitingEvaluationWithoutTimeout() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val runtime = DesktopPageBoundTokenRuntime { true }
                val evaluation = async { runCatching { runtime.evaluate("unused") } }
                runCurrent()
                val error = IllegalStateException("WebView2 runtime is missing")
                runtime.failInitialization(error)
                runCurrent()
                assertTrue(evaluation.isCompleted)
                assertEquals(error.message, evaluation.await().exceptionOrNull()?.message)
                assertFalse(runtime.requested.value)
                assertFalse(runtime.available)
                runtime.detach()
                runtime.reset()
                runtime.attach(runtime.session.value, idleTarget, runtime.pageUrl)
                assertFalse(runtime.available)
                assertFailsWith<IllegalStateException> { runtime.evaluate("unused") }
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun missingFreshDocumentTimesOutAndLeavesRuntimeUnavailable() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val runtime = DesktopPageBoundTokenRuntime { true }
                val evaluation = async { runCatching { runtime.evaluate("unused") } }
                runCurrent()
                runtime.attach(runtime.session.value, idleTarget, "about:blank")
                advanceTimeBy(10_000)
                runCurrent()
                assertTrue(evaluation.await().exceptionOrNull() is IllegalStateException)
                assertFalse(runtime.requested.value)
                assertFalse(runtime.available)
                runtime.reset()
                assertFalse(runtime.available)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun failedInitializationRemainsUnavailableAfterHostDisposal() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val runtime = DesktopPageBoundTokenRuntime { true }
                runtime.failInitialization(IllegalStateException("Host setup failed"))
                runtime.detach()
                assertFalse(runtime.available)
                assertFalse(runtime.requested.value)
                withTimeout(1_000.milliseconds) {
                    assertFailsWith<IllegalStateException> { runtime.evaluate("unused") }
                    runtime.reset()
                }
                assertFalse(runtime.available)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun resetUnloadsPageButRetainsHostAndIgnoresCallbacksFromOldSession() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val runtime = DesktopPageBoundTokenRuntime { true }
                assertFalse(runtime.hostRequested.value)
                val oldSession = runtime.session.value
                val first = async { runtime.evaluate("first") }
                runCurrent()
                assertTrue(runtime.requested.value)
                assertTrue(runtime.hostRequested.value)
                val oldUrl = runtime.pageUrl
                first.cancelAndJoin()
                runtime.reset()
                assertFalse(runtime.requested.value)
                assertTrue(runtime.hostRequested.value)
                assertEquals("about:blank", runtime.pageUrl)
                assertEquals(oldSession + 1, runtime.session.value)
                assertTrue(runtime.available)

                val second = async { runCatching { runtime.evaluate("second") } }
                runCurrent()
                assertNotEquals(oldUrl, runtime.pageUrl)
                val navigator = idleTarget
                runtime.attach(oldSession, navigator, oldUrl)
                runtime.attach(runtime.session.value, navigator, oldUrl)
                runtime.attach(runtime.session.value, navigator, "about:blank")
                runCurrent()
                runtime.detach(runtime.session.value)
                runCurrent()
                assertTrue(second.isActive)
                runtime.attach(runtime.session.value, navigator, runtime.pageUrl)
                runCurrent()
                runtime.detach(oldSession)
                runCurrent()
                assertTrue(second.isActive)
                runtime.detach(runtime.session.value)
                assertTrue(second.await().exceptionOrNull() is IllegalStateException)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun windowsHostAttachesLoadedPageRoutesScriptsAndClosesOnDisposal() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val runtime = DesktopPageBoundTokenRuntime { true }
                var view: FakePageBoundWebView? = null
                val host =
                    backgroundScope.launch {
                        runWindowsPageBoundTokenHost(runtime) { url -> FakePageBoundWebView(url).also { view = it } }
                    }
                val evaluation = async { runtime.evaluate("mint()") }
                runCurrent()
                val created = assertNotNull(view)
                assertEquals(runtime.pageUrl, created.requestedUrl)
                assertFalse(evaluation.isCompleted)

                created.loading = false
                advanceTimeBy(100)
                runCurrent()
                assertEquals("token", evaluation.await())
                assertEquals(listOf("mint()"), created.scripts)

                host.cancelAndJoin()
                assertTrue(created.closed)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun windowsHostCreationFailureReleasesWaitingEvaluation() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val runtime = DesktopPageBoundTokenRuntime { true }
                backgroundScope.launch { runWindowsPageBoundTokenHost(runtime) { error("WebView2 runtime is missing") } }
                val evaluation = async { runCatching { runtime.evaluate("unused") } }
                runCurrent()
                assertEquals("WebView2 runtime is missing", evaluation.await().exceptionOrNull()?.message)
                assertFalse(runtime.available)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private val idleTarget = PageBoundScriptTarget { _, _ -> }

    private class FakePageBoundWebView(
        initialUrl: String,
    ) : PageBoundWebView {
        override var requestedUrl = initialUrl
        var loading = true
        var closed = false
        val scripts = mutableListOf<String>()

        override fun load(url: String) {
            requestedUrl = url
            loading = true
        }

        override fun isLoading() = loading

        override fun currentUrl() = requestedUrl

        override fun evaluateJavaScript(
            script: String,
            callback: (String) -> Unit,
        ) {
            scripts += script
            callback("\"token\"")
        }

        override fun close() {
            closed = true
        }
    }
}
