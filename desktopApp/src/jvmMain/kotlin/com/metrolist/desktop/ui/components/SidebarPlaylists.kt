package com.metrolist.desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.state.app.DesktopNavigation
import com.metrolist.desktop.state.content.LibraryContentState
import com.metrolist.desktop.state.content.LibraryState
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.drag_to_reorder_x
import com.metrolist.shared.generated.resources.playlists
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.UserPlaylist
import com.metrolist.shared.ui.components.PopupContent
import com.metrolist.shared.ui.components.images.AsyncImage
import com.metrolist.shared.ui.haptics.HapticEvent
import com.metrolist.shared.ui.haptics.rememberMetrolistHaptics
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.menu.cursorContextMenu
import com.metrolist.shared.ui.menu.rememberCursorContextMenuState
import com.metrolist.shared.ui.navigation.Screen
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableColumn

private val UserPlaylist.sidebarKey: String get() = id.removePrefix("VL")

/** Playlists the user has not placed (new ones) keep their library order after the placed ones. */
internal fun orderSidebarPlaylists(
    playlists: List<UserPlaylist>,
    savedOrder: List<String>,
): List<UserPlaylist> {
    val rank = savedOrder.withIndex().associate { (index, key) -> key to index }
    return playlists.sortedBy { rank[it.sidebarKey] ?: Int.MAX_VALUE }
}

/**
 * The signed-in user's playlists under the navigation items: art plus name when the sidebar is expanded,
 * art only when it is collapsed. Right-click opens the same menu as the Library page. While [isEditing],
 * every playlist is listed with a drag handle and a checkbox for showing it.
 */
@Composable
fun SidebarPlaylists(
    isExpanded: Boolean,
    isEditing: Boolean,
) {
    val ordered = orderSidebarPlaylists(LibraryContentState.userPlaylists, LibraryState.sidebarPlaylistOrder)
    val hidden = LibraryState.sidebarHiddenPlaylists
    val playlists = if (isEditing) ordered else ordered.filterNot { it.sidebarKey in hidden }
    if (playlists.isEmpty()) return
    var playlistToRename by remember { mutableStateOf<PlaylistItem?>(null) }
    var playlistToDelete by remember { mutableStateOf<PlaylistItem?>(null) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isExpanded) 0.dp else 4.dp),
    ) {
        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (isExpanded) {
            Text(
                text = stringResource(Res.string.playlists),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        if (isEditing) {
            SidebarPlaylistEditor(playlists, hidden)
            return@Column
        }
        playlists.forEach { playlist ->
            key(playlist.id) {
                SidebarPlaylistEntry(
                    playlist = playlist,
                    isExpanded = isExpanded,
                    onRename = { playlistToRename = it },
                    onDelete = { playlistToDelete = it },
                )
            }
        }
    }
    PopupContent(playlistToRename) { PlaylistRenameDialog(it) { playlistToRename = null } }
    PopupContent(playlistToDelete) { PlaylistDeleteDialog(it) { playlistToDelete = null } }
}

@Composable
private fun SidebarPlaylistEntry(
    playlist: UserPlaylist,
    isExpanded: Boolean,
    onRename: (PlaylistItem) -> Unit,
    onDelete: (PlaylistItem) -> Unit,
) {
    val contextMenu = rememberCursorContextMenuState()
    val open = { DesktopNavigation.navigate(Screen.Playlist(playlist.id)) }
    if (isExpanded) {
        NavigationDrawerItem(
            selected = false,
            onClick = open,
            icon = { SidebarPlaylistArt(playlist.thumbnailUrl, 32.dp) },
            label = {
                Text(
                    playlist.name,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).cursorContextMenu(contextMenu),
        )
    } else {
        Box(
            modifier =
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .cursorContextMenu(contextMenu)
                    .clickable(onClick = open)
                    .padding(4.dp)
                    .semantics { contentDescription = playlist.name },
        ) {
            SidebarPlaylistArt(playlist.thumbnailUrl, 48.dp)
        }
    }
    if (contextMenu.expanded) {
        // Resolved when the menu opens: the item carries the edit rights the sidebar entry does not.
        val item = remember(playlist.id) { LibraryContentState.playlistItemFor(playlist) }
        PlaylistContextMenu(
            playlist = item,
            expanded = contextMenu.expanded,
            offset = contextMenu.offset,
            pinnedId = item.id,
            onRename = { onRename(item) }.takeIf { item.isEditable },
            onDelete = { onDelete(item) },
            onDismiss = contextMenu::dismiss,
        )
    }
}

@Composable
private fun SidebarPlaylistEditor(
    playlists: List<UserPlaylist>,
    hidden: Set<String>,
) {
    val haptics = rememberMetrolistHaptics()
    ReorderableColumn(
        list = playlists,
        onSettle = { from, to ->
            if (from != to) {
                LibraryState.saveSidebarPlaylistOrder(
                    playlists.map { it.sidebarKey }.toMutableList().apply { add(to, removeAt(from)) },
                )
            }
        },
        onMove = { haptics.perform(HapticEvent.DRAG_SNAP) },
        modifier = Modifier.fillMaxWidth(),
    ) { _, playlist, isDragging ->
        key(playlist.id) {
            ReorderableItem {
                EditingSidebarPlaylistEntry(
                    playlist = playlist,
                    visible = playlist.sidebarKey !in hidden,
                    isDragging = isDragging,
                    handleModifier = Modifier.draggableHandle(onDragStarted = { haptics.perform(HapticEvent.DRAG_START) }),
                )
            }
        }
    }
}

// Mirrors the navigation items' edit row so both lists read as one editor.
@Composable
private fun EditingSidebarPlaylistEntry(
    playlist: UserPlaylist,
    visible: Boolean,
    isDragging: Boolean,
    handleModifier: Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val contentColor = if (visible) colorScheme.onSurface else colorScheme.onSurface.copy(alpha = 0.3f)
    val handleInteractionSource = remember { MutableInteractionSource() }
    val isHandleHovered by handleInteractionSource.collectIsHoveredAsState()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .background(
                    color = if (isDragging) colorScheme.secondaryContainer else Color.Transparent,
                    shape = MaterialTheme.shapes.small,
                ).padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.alpha(if (visible) 1f else 0.3f)) { SidebarPlaylistArt(playlist.thumbnailUrl, 32.dp) }
        Spacer(Modifier.width(12.dp))
        Text(
            playlist.name,
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Checkbox(
            checked = visible,
            onCheckedChange = { LibraryState.toggleSidebarPlaylist(playlist.sidebarKey) },
            colors = CheckboxDefaults.colors(checkedColor = colorScheme.primary),
        )
        Icon(
            MetrolistIcons.Default.DragIndicator,
            contentDescription = stringResource(Res.string.drag_to_reorder_x, playlist.name),
            tint = if (isDragging || isHandleHovered) colorScheme.primary else colorScheme.onSurfaceVariant,
            modifier = handleModifier.hoverable(handleInteractionSource).size(24.dp).padding(start = 4.dp),
        )
    }
}

@Composable
private fun SidebarPlaylistArt(
    url: String?,
    size: Dp,
) {
    val shape = RoundedCornerShape(if (size > 40.dp) 10.dp else 6.dp)
    Box(
        modifier = Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (url.isNullOrBlank()) {
            Icon(
                MetrolistIcons.AutoMirrored.Filled.PlaylistPlay,
                contentDescription = null,
                modifier = Modifier.size(size / 2),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            AsyncImage(url = url, modifier = Modifier.size(size), shape = shape)
        }
    }
}
