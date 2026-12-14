/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.settings

import com.russhwolf.settings.Settings as KmpSettings

/** The master switch gates everything: turning it off makes a stale active flag inert. */
object IncognitoPolicy {
    const val ENABLED_KEY = "incognitoModeEnabled"
    const val SHOW_IN_MENU_KEY = "incognitoShowInProfileMenu"
    const val RESET_ON_RESTART_KEY = "incognitoResetOnRestart"
    const val ACTIVE_KEY = "incognitoActive"

    fun isIncognito(
        modeEnabled: Boolean,
        active: Boolean,
    ): Boolean = modeEnabled && active

    fun showQuickToggle(
        modeEnabled: Boolean,
        showInProfileMenu: Boolean,
    ): Boolean = modeEnabled && showInProfileMenu

    internal fun resetOnStart(settings: KmpSettings) {
        if (settings.getBoolean(RESET_ON_RESTART_KEY, true) && settings.getBoolean(ACTIVE_KEY, false)) {
            settings.putBoolean(ACTIVE_KEY, false)
        }
    }
}
