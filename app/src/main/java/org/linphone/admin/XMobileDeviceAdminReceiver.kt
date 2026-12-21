/*
 * Copyright (c) 2010-2023 Belledonne Communications SARL.
 * XMobile lab Device Admin receiver (Device Owner / active admin via ADB).
 */
package org.linphone.admin

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import org.linphone.core.tools.Log

class XMobileDeviceAdminReceiver : DeviceAdminReceiver() {
    companion object {
        private const val TAG = "[XMobile Device Admin]"
    }

    override fun onEnabled(context: Context, intent: Intent) {
        Log.i("$TAG Enabled")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Log.i("$TAG Disabled")
    }
}
