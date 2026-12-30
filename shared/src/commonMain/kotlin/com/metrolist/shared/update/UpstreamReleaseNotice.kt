package com.metrolist.shared.update

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.metrolist.shared.BuildConfig
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.dismiss
import com.metrolist.shared.generated.resources.upstream_release_available_message
import com.metrolist.shared.generated.resources.upstream_release_available_title
import com.metrolist.shared.generated.resources.upstream_release_view
import com.metrolist.shared.network.createHttpClient
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.AlertDialog
import com.metrolist.shared.ui.components.PopupContent
import com.metrolist.shared.utils.openUrl
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.hours

private val CHECK_INTERVAL = 6.hours

/** Makes no request until the Devtools switch is on, and only links to the release: the fork updates itself separately. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UpstreamReleaseNotice() {
    val enabled = Settings.shared.notifyUpstreamReleases
    var release by remember(enabled) { mutableStateOf<LatestRelease?>(null) }
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        val client = createHttpClient()
        try {
            while (true) {
                client.fetchNewerUpstreamRelease()?.let { newer ->
                    if (newer.version != Settings.shared.dismissedUpstreamRelease) release = newer
                }
                delay(CHECK_INTERVAL)
            }
        } finally {
            client.close()
        }
    }

    fun dismiss() {
        release?.let { Settings.shared.dismissedUpstreamRelease = it.version }
        release = null
    }
    PopupContent(release) { available ->
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(stringResource(Res.string.upstream_release_available_title, available.version)) },
            text = { Text(stringResource(Res.string.upstream_release_available_message, BuildConfig.APP_VERSION)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        openUrl(available.htmlUrl)
                        dismiss()
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.upstream_release_view)) }
            },
            dismissButton = {
                TextButton(onClick = ::dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.dismiss)) }
            },
        )
    }
}

private suspend fun HttpClient.fetchNewerUpstreamRelease(): LatestRelease? =
    try {
        val response = get(UPSTREAM_LATEST_RELEASE_URL) { header(HttpHeaders.Accept, "application/vnd.github+json") }
        newerLatestRelease(response.bodyAsText(), BuildConfig.APP_VERSION)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
