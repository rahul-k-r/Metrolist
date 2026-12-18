package com.metrolist.desktop.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
                assertFalse(runtime.available)
                runtime.attach(idleView)
                assertFalse(runtime.available)
                assertFailsWith<IllegalStateException> { runtime.evaluate("unused") }
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun failedInitializationRemainsUnavailableAfterResetAndDetach() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val runtime = DesktopPageBoundTokenRuntime { true }
                runtime.failInitialization(IllegalStateException("Host setup failed"))
                runtime.detach(idleView)
                assertFalse(runtime.available)
                withTimeout(1_000.milliseconds) {
                    assertFailsWith<IllegalStateException> { runtime.evaluate("unused") }
                    runtime.reset()
                }
                assertFalse(runtime.available)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private val idleView =
        object : TokenWebView {
            override fun isReady() = true

            override fun navigate(url: String) = Unit

            override fun hasLoaded(url: String) = true

            override fun evaluateJavaScript(
                script: String,
                callback: (String) -> Unit,
            ) = Unit
        }
}
