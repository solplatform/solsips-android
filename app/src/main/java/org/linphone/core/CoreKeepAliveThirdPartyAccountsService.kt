/*
 * Copyright (c) 2010-2023 Belledonne Communications SARL.
 *
 * This file is part of linphone-android
 * (see https://www.linphone.org).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.linphone.core

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.core.tools.Log
import org.linphone.utils.KeepAliveStatus

/**
 * Keep SIP REGISTER alive without FCM.
 *
 * The Service holds a permanent PARTIAL_WAKE_LOCK (CPU) and a WifiLock, listens for network
 * changes and pings the registration every 90 s, so the SIP contact stays fresh in background.
 * It also watches deep + light Doze transitions — that is the moment Android/OEM power
 * managers start dropping things — but it does nothing intrusive there: no screen wake-up,
 * no notification posted "just in case". That matters in practice: a screen flash or a
 * background notification posted while nothing was broken is exactly what OEM behaviour
 * engines (observed on the lab device as `com.vivo.abe`) flag as abnormal and stop the app for.
 *
 * Doze interception can only be a dynamic receiver (AOSP sends DEVICE_IDLE_MODE_CHANGED with
 * FLAG_RECEIVER_REGISTERED_ONLY), so to fire at all the process must stay alive — which is why
 * the wake lock is held for the whole Service lifetime. No AlarmManager timer, no screen blink.
 *
 * The ongoing foreground notification is re-asserted as well (see
 * NotificationsManager.ensureKeepAliveServiceForegroundNotification), but only when it really
 * disappeared: with an icon gone the user can't tell background calls are still working.
 */
@MainThread
class CoreKeepAliveThirdPartyAccountsService : Service() {
    companion object {
        private const val TAG = "[Core Keep Alive Third Party Accounts Service]"
        private const val LIGHT_IDLE_ACTION = "android.os.action.LIGHT_DEVICE_IDLE_MODE_CHANGED"
        private const val REG_HEALTH_INTERVAL_MS = 90_000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var dozeReceiverRegistered = false
    private var networkCallbackRegistered = false

    private var keepAliveWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val regHealthRunnable = object : Runnable {
        override fun run() {
            pingSip("reg-health")
            // The heartbeat also tells us (on the next start) whether the app was stopped by
            // Android/OEM while it was supposed to keep running in background.
            KeepAliveStatus.writeHeartbeat(applicationContext)
            // Doze / OEM power managers can drop the ongoing Service notification while the
            // Service keeps running: restore it if it's gone (no-op when still displayed).
            coreContext.notificationsManager.ensureKeepAliveServiceForegroundNotification("reg-health")
            mainHandler.postDelayed(this, REG_HEALTH_INTERVAL_MS)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Log.i("$TAG Network available, ping SIP")
            pingSip("network-available")
        }

        override fun onLost(network: Network) {
            Log.w("$TAG Network lost")
        }
    }

    private val dozeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            when (intent.action) {
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    if (pm.isDeviceIdleMode) {
                        onDozeEnter("deep")
                    } else {
                        Log.i("$TAG Doze EXIT (deep)")
                        KeepAliveStatus.onDozeExit()
                        coreContext.notificationsManager.ensureKeepAliveServiceForegroundNotification(
                            "doze-exit-deep"
                        )
                    }
                }
                LIGHT_IDLE_ACTION -> {
                    if (isLightDeviceIdle(pm)) {
                        onDozeEnter("light")
                    } else {
                        Log.i("$TAG Doze EXIT (light)")
                        KeepAliveStatus.onDozeExit()
                        coreContext.notificationsManager.ensureKeepAliveServiceForegroundNotification(
                            "doze-exit-light"
                        )
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i("$TAG Created")
        acquireCpuAndWifiLocks()
        registerPassiveNetworkCallback()
        registerDozeReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i("$TAG onStartCommand")
        coreContext.notificationsManager.onKeepAliveServiceStarted(this)
        pingSip("service-start", forceRefresh = true)
        mainHandler.removeCallbacks(regHealthRunnable)
        mainHandler.postDelayed(regHealthRunnable, REG_HEALTH_INTERVAL_MS)
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i("$TAG Task removed, keeping Service and notification alive")
        // Swiping the app away from the recents doesn't stop the Service; make sure the ongoing
        // notification is still there (it is only re-posted when it really disappeared).
        coreContext.notificationsManager.ensureKeepAliveServiceForegroundNotification("task-removed")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        Log.i("$TAG onDestroy")
        mainHandler.removeCallbacks(regHealthRunnable)
        unregisterDozeReceiver()
        releaseNetwork()
        releaseKeepAliveLock(keepAliveWakeLock)
        keepAliveWakeLock = null
        wifiLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wifiLock = null
        coreContext.notificationsManager.onKeepAliveServiceDestroyed()
        super.onDestroy()
    }

    override fun onBind(p0: Intent?): IBinder? {
        return null
    }

    private fun onDozeEnter(kind: String) {
        Log.i("$TAG Doze ENTER ($kind), CPU lock + REGISTER only")
        KeepAliveStatus.onDozeEnter()
        acquireCpuAndWifiLocks()
        // Entering Doze is when the system may start dropping the ongoing notification
        coreContext.notificationsManager.ensureKeepAliveServiceForegroundNotification("doze-enter-$kind")
        pingSip("doze-enter-$kind", forceRefresh = true)
    }

    private fun registerDozeReceiver() {
        if (dozeReceiverRegistered) return
        val filter = IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            filter.addAction(LIGHT_IDLE_ACTION)
        }
        ContextCompat.registerReceiver(
            this,
            dozeReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        dozeReceiverRegistered = true
        Log.i("$TAG Doze receiver registered (deep + light)")
    }

    private fun unregisterDozeReceiver() {
        if (!dozeReceiverRegistered) return
        try {
            unregisterReceiver(dozeReceiver)
        } catch (e: Exception) {
            Log.w("$TAG Doze receiver already unregistered: $e")
        }
        dozeReceiverRegistered = false
    }

    private fun acquireCpuAndWifiLocks() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val existingKeepAlive = keepAliveWakeLock
        if (existingKeepAlive == null || !existingKeepAlive.isHeld) {
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xmobile:keepalive")
            lock.setReferenceCounted(false)
            lock.acquire()
            keepAliveWakeLock = lock
            Log.i("$TAG PARTIAL_WAKE_LOCK held for service lifetime (no white-list needed)")
        }
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        val existingWifi = wifiLock
        if (existingWifi == null || !existingWifi.isHeld) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wm.createWifiLock(mode, "xmobile:wifi")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
        }
    }

    private fun registerPassiveNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        try {
            cm.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
            Log.i("$TAG DefaultNetworkCallback registered (passive, no requestNetwork)")
        } catch (e: Exception) {
            Log.e("$TAG registerDefaultNetworkCallback failed: $e")
        }
    }

    private fun releaseNetwork() {
        if (!networkCallbackRegistered) return
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        try {
            cm.unregisterNetworkCallback(networkCallback)
        } catch (e: Exception) {
            Log.w("$TAG NetworkCallback already unregistered: $e")
        }
        networkCallbackRegistered = false
    }

    private fun releaseKeepAliveLock(lock: PowerManager.WakeLock?) {
        if (lock?.isHeld == true) {
            lock.release()
        }
    }

    private fun isLightDeviceIdle(pm: PowerManager): Boolean {
        return try {
            PowerManager::class.java.getMethod("isLightDeviceIdleMode").invoke(pm) as Boolean
        } catch (_: Exception) {
            false
        }
    }

    private fun pingSip(reason: String, forceRefresh: Boolean = false) {
        try {
            if (coreContext.isReady()) {
                coreContext.pingSipRegistration(reason, forceRefresh)
            }
        } catch (_: UninitializedPropertyAccessException) {
            Log.w("$TAG CoreContext not initialized ($reason)")
        }
    }
}
