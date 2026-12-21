/*
 * Copyright (c) 2026 XMobile
 *
 * Lab (Developer options) screen.
 *
 * Only visible when Android "Developer options" are enabled (see DevMode).
 * Lets a developer switch between the default push (FCM) delivery mode and
 * the legacy foreground keep-alive mode, and shows what the
 * build-install-debug.cmd helper would apply via adb.
 */
package org.linphone.ui.main.settings.viewmodel

import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.annotation.UiThread
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.core.tools.Log
import org.linphone.ui.GenericViewModel
import org.linphone.utils.DozeShellController
import org.linphone.utils.KeepAliveStatus
import rikka.shizuku.Shizuku

class LabViewModel
    @UiThread
    constructor() : GenericViewModel() {
    companion object {
        private const val TAG = "[Lab ViewModel]"
    }

    /** True when Developer options are enabled on the device (menu visibility gate). */
    val developerModeEnabled = MutableLiveData<Boolean>()

    /** True if battery optimizations are ignored for this app. */
    val batteryOptimizationIgnored = MutableLiveData<Boolean>()

    /** True when notifications permission is granted (Android 13+). */
    val notificationsGranted = MutableLiveData<Boolean>()

    /** True only on Android 13+ where notifications is a real runtime permission. */
    val notificationsRequestSupported = MutableLiveData<Boolean>()

    /** Human-readable status line for notifications permission. */
    val notificationsStatusText = MutableLiveData<String>()

    /** Human-readable background delivery status, built from [KeepAliveStatus]. */
    val keepAliveStatusText = MutableLiveData<String>()

    /** True while the "Disable Doze" batch is running. */
    val dozeApplyInProgress = MutableLiveData<Boolean>().apply { value = false }

    /** Human-readable Doze / whitelist / shell status shown on the Lab screen. */
    val dozeStatusText = MutableLiveData<String>()

    /** Output log of the last "Disable Doze" batch (one "$ cmd" + output per command). */
    val dozeLogText = MutableLiveData<String>()

    private var cachedContext: Context? = null

    private var shizukuListenerRegistered = false

    /** Fires when Shizuku answers our permission request; then applies the batch. */
    private val shizukuPermissionListener = object : Shizuku.OnRequestPermissionResultListener {
        override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
            if (requestCode != DozeShellController.PERMISSION_REQUEST_CODE) return
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                Log.i("$TAG Shizuku permission granted, applying Doze batch")
                applyDozeAll()
            } else {
                Log.w("$TAG Shizuku permission denied")
                val context = cachedContext ?: return
                showRedToast(R.string.lab_doze_permission_denied_toast, R.drawable.warning_circle)
            }
        }
    }

    private fun refreshBatteryStatus(context: Context) {
        val powerManager = context.getSystemService(PowerManager::class.java)
        batteryOptimizationIgnored.postValue(
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
        )
    }

    private fun refreshNotificationsStatus(context: Context) {
        val sdk = android.os.Build.VERSION.SDK_INT
        val supported = sdk >= android.os.Build.VERSION_CODES.TIRAMISU
        notificationsRequestSupported.postValue(supported)
        if (!supported) {
            notificationsGranted.postValue(true) // not a runtime permission before 13
            notificationsStatusText.postValue(context.getString(R.string.lab_notifications_not_required))
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.POST_NOTIFICATIONS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        notificationsGranted.postValue(granted)
        notificationsStatusText.postValue(
            context.getString(
                if (granted) R.string.lab_notifications_supported else R.string.lab_notifications_denied
            )
        )
    }

    @WorkerThread
    fun initialize(context: Context) {
        cachedContext = context.applicationContext
        developerModeEnabled.postValue(org.linphone.utils.DevMode.isDeveloperOptionsEnabled(context))
        refreshBatteryStatus(context)
        refreshNotificationsStatus(context)
        registerShizukuPermissionListener()
        refreshShellStatus(context)
        refreshKeepAliveStatus(context)
    }

    @UiThread
    fun refreshStatus(context: Context) {
        refreshBatteryStatus(context)
        refreshNotificationsStatus(context)
        refreshShellStatus(context)
        refreshKeepAliveStatus(context)
    }

    /**
     * Builds the background delivery status shown on the Lab screen, so the mode can be
     * verified on the device itself (no adb needed).
     */
    @UiThread
    private fun refreshKeepAliveStatus(context: Context) {
        KeepAliveStatus.refreshPersisted(context)
        val enabled = corePreferences.keepServiceAlive
        val lines = ArrayList<String>()

        if (!enabled) {
            lines.add(context.getString(R.string.lab_status_mode_off))
        } else {
            lines.add(
                context.getString(
                    if (KeepAliveStatus.serviceRunning) {
                        R.string.lab_status_service_running
                    } else {
                        R.string.lab_status_service_stopped
                    }
                )
            )
            lines.add(
                context.getString(
                    if (KeepAliveStatus.notificationPosted) {
                        R.string.lab_status_notification_yes
                    } else {
                        R.string.lab_status_notification_no
                    }
                )
            )
            lines.add(
                context.getString(
                    R.string.lab_status_refreshes,
                    KeepAliveStatus.notificationRefreshCount,
                    formatStatusTime(context, KeepAliveStatus.lastNotificationRefreshAt)
                )
            )
            lines.add(
                context.getString(
                    R.string.lab_status_doze,
                    KeepAliveStatus.dozeEnterCount,
                    KeepAliveStatus.dozeExitCount
                )
            )
        }

        lines.add(
            if (KeepAliveStatus.gapCount == 0) {
                context.getString(R.string.lab_status_gaps_never)
            } else {
                context.getString(
                    R.string.lab_status_gaps,
                    KeepAliveStatus.gapCount,
                    formatStatusTime(context, KeepAliveStatus.lastGapAt)
                )
            }
        )
        keepAliveStatusText.postValue(lines.joinToString("\n"))
    }

    private fun formatStatusTime(context: Context, timestamp: Long): String {
        if (timestamp <= 0L) return context.getString(R.string.lab_status_never)
        return android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(timestamp))
    }

    // --- Doze / shell rights (whole device), executed through Shizuku -------------

    private fun registerShizukuPermissionListener() {
        if (shizukuListenerRegistered) return
        shizukuListenerRegistered = true
        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (e: Throwable) {
            Log.w("$TAG addRequestPermissionResultListener failed: $e")
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (!shizukuListenerRegistered) return
        shizukuListenerRegistered = false
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (e: Throwable) {
            Log.w("$TAG removeRequestPermissionResultListener failed: $e")
        }
    }

    /**
     * Refreshes the "Doze / shell rights" label. When Shizuku has no granted permission a
     * localized hint is shown instead (the copy-commands fallback covers that case).
     */
    private fun refreshShellStatus(context: Context) {
        val granted = DozeShellController.isShizukuRunning() && DozeShellController.isPermissionGranted()
        if (!granted) {
            dozeStatusText.postValue(context.getString(R.string.lab_doze_status_no_shell))
            return
        }
        viewModelScope.launch {
            val summary = withContext(Dispatchers.IO) { queryDozeStatus(context) }
            dozeStatusText.postValue(summary)
        }
    }

    private fun queryDozeStatus(context: Context): String {
        val dump = DozeShellController.runCommand("dumpsys deviceidle")
        val whitelist = DozeShellController.runCommand("dumpsys deviceidle whitelist")
        val dozeState = when {
            Regex("mEnabled=(false|0)").containsMatchIn(dump) || dump.contains("Doze disabled") ->
                context.getString(R.string.lab_doze_device_state_off)
            Regex("mEnabled=(true|1)").containsMatchIn(dump) || dump.contains("mEnabled") ->
                context.getString(R.string.lab_doze_device_state_on)
            else -> context.getString(R.string.lab_doze_device_state_unknown)
        }
        val app = DozeShellController.applicationId
        val wlState = context.getString(
            if (whitelist.contains(app)) {
                R.string.lab_doze_whitelist_yes
            } else {
                R.string.lab_doze_whitelist_no
            }
        )
        Log.i("$TAG Doze status: state=$dozeState, whitelist contains [$app]=$wlState")
        return context.getString(R.string.lab_doze_status_summary, dozeState, wlState)
    }

    /**
     * Runs the whole command batch from scripts/build-install-debug.ps1 on the device
     * through Shizuku (shell uid 2000). Does not touch keep-alive mode settings.
     */
    fun applyDozeAll() {
        val context = cachedContext ?: return
        if (dozeApplyInProgress.value == true) return
        if (!DozeShellController.isShizukuRunning()) {
            showRedToast(R.string.lab_doze_no_shizuku_toast, R.drawable.warning_circle)
            return
        }
        if (!DozeShellController.isPermissionGranted()) {
            if (!DozeShellController.requestPermission()) {
                showRedToast(R.string.lab_doze_no_shizuku_toast, R.drawable.warning_circle)
            }
            return
        }
        dozeApplyInProgress.postValue(true)
        dozeStatusText.postValue(context.getString(R.string.lab_doze_started))
        viewModelScope.launch {
            val (log, failed) = withContext(Dispatchers.IO) {
                val builder = StringBuilder()
                var anyFailed = false
                for (command in DozeShellController.commandLines()) {
                    val output = DozeShellController.runCommand(command)
                    if (output.startsWith("error:")) anyFailed = true
                    builder.append("$ ").append(command).append('\n')
                    builder.append(output).append("\n\n")
                }
                builder.toString().trim() to anyFailed
            }
            dozeLogText.postValue(log.ifEmpty { context.getString(R.string.lab_doze_log_empty) })
            dozeApplyInProgress.postValue(false)
            if (failed) {
                showRedToast(R.string.lab_doze_failed_toast, R.drawable.warning_circle)
            } else {
                showGreenToast(R.string.lab_doze_done_toast, R.drawable.check)
            }
            refreshShellStatus(context)
        }
    }
}
