package com.metrolist.android.playback

import com.metrolist.shared.deviceconnect.DeviceConnectManager.PeerDevice
import com.metrolist.shared.deviceconnect.DeviceConnectManager.PeerState

internal data class DeviceSwitchAction(
    val targetDeviceId: String,
    val label: String,
)

internal fun deviceSwitchAction(
    localDeviceId: String,
    sessionActive: Boolean,
    sessionTargetId: String?,
    peers: List<PeerDevice>,
): DeviceSwitchAction? {
    if (localDeviceId.isEmpty()) return null
    if (sessionActive && sessionTargetId != null && sessionTargetId != localDeviceId) {
        val target = peers.firstOrNull { it.id == sessionTargetId }
        return DeviceSwitchAction(localDeviceId, "Playing on ${target?.displayName() ?: "another device"}")
    }
    val peer =
        peers
            .filter { it.state == PeerState.CONNECTED }
            .minByOrNull { it.name.lowercase() }
            ?: return null
    return DeviceSwitchAction(peer.id, "Play on ${peer.displayName() ?: "other device"}")
}

private fun PeerDevice.displayName(): String? = name.ifBlank { model }.ifBlank { null }
