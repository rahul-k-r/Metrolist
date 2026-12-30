package com.metrolist.desktop.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.metrolist.desktop.state.app.AppState
import com.metrolist.desktop.state.content.LibraryContentState
import com.metrolist.desktop.utils.pickDesktopFile
import com.metrolist.desktop.utils.playlistCoverExtensions
import com.metrolist.desktop.utils.readPlaylistCover
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.action_cannot_be_undone
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.delete
import com.metrolist.shared.generated.resources.delete_playlist_confirm
import com.metrolist.shared.generated.resources.edit_playlist_cover
import com.metrolist.shared.generated.resources.error_occurred
import com.metrolist.shared.generated.resources.playlist_cover_updated
import com.metrolist.shared.generated.resources.remove_from_library
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.ui.components.AlertDialog
import com.metrolist.shared.ui.components.PlaylistEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun rememberDesktopPlaylistEditor(): PlaylistEditor {
    val coverPickerTitle by rememberUpdatedState(stringResource(Res.string.edit_playlist_cover))
    val coverUpdatedText by rememberUpdatedState(stringResource(Res.string.playlist_cover_updated))
    return remember {
        PlaylistEditor(
            scope = AppState.scope,
            update = LibraryContentState::updatePlaylist,
            loadDescription = LibraryContentState::loadPlaylistDescription,
            canEditRemote = { GlobalYouTubeRepository.instance.canManagePlaylists() },
            pickCover = {
                pickDesktopFile(coverPickerTitle, playlistCoverExtensions.toList())?.let { file ->
                    withContext(Dispatchers.IO) { readPlaylistCover(file) }
                }
            },
            saveCover = { playlist, image, uploadToYouTube ->
                LibraryContentState.savePlaylistCover(playlist, image, uploadToYouTube).onSuccess {
                    AppState.scope.launch { AppState.snackbarHostState.showSnackbar(coverUpdatedText) }
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlaylistDeleteDialog(
    playlist: PlaylistItem,
    onDismiss: () -> Unit,
) {
    // A playlist the user owns is deleted; anything else is only removed from the library.
    val deletesPlaylist = playlist.isLocal || playlist.isEditable
    var failed by remember(playlist.id) { mutableStateOf(false) }
    val cancelFocusRequester = remember { FocusRequester() }
    LaunchedEffect(playlist.id) { cancelFocusRequester.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (deletesPlaylist) stringResource(Res.string.delete_playlist_confirm) else playlist.title) },
        text = {
            Column {
                Text(stringResource(if (deletesPlaylist) Res.string.action_cannot_be_undone else Res.string.remove_from_library))
                if (failed) Text(stringResource(Res.string.error_occurred), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    LibraryContentState.deletePlaylist(playlist) { result ->
                        result.onSuccess { onDismiss() }
                        result.onFailure { failed = true }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(if (deletesPlaylist) Res.string.delete else Res.string.remove_from_library))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.focusRequester(cancelFocusRequester),
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(Res.string.cancel)) }
        },
    )
}
