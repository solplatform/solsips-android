/*
 * Copyright (c) 2026 XMobile
 *
 * Runtime status of the background keep-alive mode.
 *
 * The Lab screen shows these values, so it is possible to see whether background delivery
 * actually works without using adb (see docs/BACKGROUND_CALLS.md).
 *
 * Everything is in memory except the heartbeat, which is persisted: comparing the last known
 * heartbeat with the current time tells us that the app was stopped by Android / the OEM while
 * the mode was supposed to keep it alive.
 */
package org.linphone.utils

import android.content.Context
import org.linphone.core.tools.Log

object KeepAliveStatus {
    private const val TAG = "[Keep Alive Status]"
    private const val PREFS = "xmobile_keep_alive_status"
    private const val KEY_LAST_HEARTBEAT = "last_heartbeat_ms"
    private const val KEY_GAP_COUNT = "gap_count"
    private const val KEY_LAST_GAP = "last_gap_ms"

    /** A gap longer than this between two heartbeats means the app wasn't running. */
    private const val GAP_DETECTION_MS = 5 * 60 * 1000L

    /** True while the foreground keep-alive Service is running. */
    @Volatile var serviceRunning: Boolean = false
        private set

    /** Last known state of the ongoing notification in the status bar / shade. */
    @Volatile var notificationPosted: Boolean = false
        private set

    @Volatile var notificationRefreshCount: Int = 0
        private set

    @Volatile var lastNotificationRefreshReason: String = ""
        private set

    @Volatile var lastNotificationRefreshAt: Long = 0L
        private set

    @Volatile var dozeEnterCount: Int = 0
        private set

    @Volatile var dozeExitCount: Int = 0
        private set

    /** How many times background delivery was interrupted (app not running for > 5 minutes). */
    @Volatile var gapCount: Int = 0
        private set

    @Volatile var lastGapAt: Long = 0L
        private set

    fun onServiceStarted(context: Context) {
        serviceRunning = true
        detectGap(context)
        writeHeartbeat(context)
    }

    fun onServiceStopped() {
        serviceRunning = false
        notificationPosted = false
    }

    fun onNotificationPosted(reason: String) {
        notificationRefreshCount++
        lastNotificationRefreshReason = reason
        lastNotificationRefreshAt = System.currentTimeMillis()
        notificationPosted = true
    }

    /** Called whenever the presence of the notification was checked. */
    fun onNotificationPresenceChecked(displayed: Boolean) {
        notificationPosted = displayed
    }

    fun onDozeEnter() {
        dozeEnterCount++
    }

    fun onDozeExit() {
        dozeExitCount++
    }

    /**
     * Heartbeat written by the keep-alive Service every registration health check.
     */
    fun writeHeartbeat(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_HEARTBEAT, System.currentTimeMillis()).apply()
    }

    private fun detectGap(context: Context) {
        val prefs = prefs(context)
        val last = prefs.getLong(KEY_LAST_HEARTBEAT, 0L)
        if (last == 0L) return

        val gap = System.currentTimeMillis() - last
        if (gap <= GAP_DETECTION_MS) return

        val count = prefs.getInt(KEY_GAP_COUNT, 0) + 1
        prefs.edit().putInt(KEY_GAP_COUNT, count).putLong(KEY_LAST_GAP, last).apply()
        gapCount = count
        lastGapAt = last
        Log.w("$TAG Background delivery was interrupted, nothing ran for [${gap / 1000}s]")
    }

    /** Restores the persisted counters (called when the Lab screen is opened). */
    fun refreshPersisted(context: Context) {
        val prefs = prefs(context)
        gapCount = prefs.getInt(KEY_GAP_COUNT, 0)
        lastGapAt = prefs.getLong(KEY_LAST_GAP, 0L)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
