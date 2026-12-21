/*
 * Copyright (c) 2026 XMobile
 *
 * Detection utilities for Android "Developer options" and XMobile lab mode.
 *
 * The lab menu (foreground keep-alive vs push, ADB rights helper) is only shown
 * when the device has Developer options enabled. No hidden privileges are
 * granted by this class itself: it only gates *visibility* of the lab UI.
 */
package org.linphone.utils

import android.content.Context
import android.provider.Settings
import org.linphone.core.tools.Log

object DevMode {
    private const val TAG = "[Dev Mode]"

    private const val SETTING_DEVELOPMENT_ENABLED = "development_settings_enabled"
    private const val SETTING_ADB_ENABLED = "adb_enabled"

    /** True when the user enabled "Developer options" on this device. */
    fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver,
                SETTING_DEVELOPMENT_ENABLED,
                0
            ) != 0
        } catch (e: Exception) {
            Log.w("$TAG Failed to read development_settings_enabled: $e")
            false
        }
    }

    /** True when USB (or wireless) debugging is currently enabled. */
    fun isAdbEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, SETTING_ADB_ENABLED, 0) != 0
        } catch (e: Exception) {
            Log.w("$TAG Failed to read adb_enabled: $e")
            false
        }
    }

    /**
     * Gate for the lab menu. It must *not* be visible on production devices that
     * don't have Developer options switched on.
     */
    fun isLabVisible(context: Context): Boolean {
        return isDeveloperOptionsEnabled(context)
    }
}
