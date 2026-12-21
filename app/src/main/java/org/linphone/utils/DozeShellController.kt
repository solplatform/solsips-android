/*
 * Copyright (c) 2026 XMobile
 *
 * On-device Doze / background-rights controller for the Lab screen.
 *
 * A normal app process cannot run `dumpsys deviceidle`, `cmd appops ...` etc. — they
 * need a shell (uid 2000) or root. This controller runs the *same* command batch as
 * scripts/build-install-debug.ps1, but on the device itself, through Shizuku
 * (rikka.shizuku.Shizuku, no PC required). When Shizuku is not running the caller can
 * fall back to copying the command block into aShell You / LADB / an adb shell.
 *
 * Commands are shell-native on purpose: no "adb" prefix, no "adb shell" — they run
 * already inside the shell.
 *
 * This only disables Doze / grants background rights; the existing keep-alive mode
 * (CoreKeepAliveThirdPartyAccountsService) is intentionally left untouched.
 */
package org.linphone.utils

import android.content.pm.PackageManager
import android.os.Process
import org.linphone.BuildConfig
import org.linphone.core.tools.Log
import rikka.shizuku.Shizuku

object DozeShellController {
    private const val TAG = "[Doze Shell]"

    /** Request code used for the Shizuku permission dialog. */
    const val PERMISSION_REQUEST_CODE = 20261

    /** Brand/application id from the build (solsip/xmobile/...), never hardcoded. */
    val applicationId: String
        get() = BuildConfig.APPLICATION_ID

    /** Uid of our own app on this device (used by netpolicy whitelist). */
    val appUid: String
        get() = Process.myUid().toString()

    /**
     * The exact batch applied by scripts/build-install-debug.ps1:
     * whole-device Doze off first (`dumpsys deviceidle disable`), then Doze/battery
     * whitelist, appops for background execution, background data and low_power.
     */
    fun commandLines(): List<String> {
        val app = applicationId
        val uid = appUid
        return listOf(
            "dumpsys deviceidle disable",
            "dumpsys deviceidle whitelist +$app",
            "cmd deviceidle whitelist +$app",
            "cmd appops set $app RUN_IN_BACKGROUND allow",
            "cmd appops set $app RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set $app START_FOREGROUND allow",
            "cmd appops set $app WAKE_LOCK allow",
            "cmd netpolicy set restrict-background false",
            "settings put global low_power 0",
            "cmd netpolicy add restrict-background-whitelist $uid"
        )
    }

    /** One single buffer to paste into aShell You / LADB / an adb shell. */
    fun copyBlock(): String = commandLines().joinToString("\n")

    // --- Shizuku availability / permission ---------------------------------------

    /** True when the Shizuku (or Sui) server is reachable. */
    fun isShizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Throwable) {
        Log.w("$TAG pingBinder failed: $e")
        false
    }

    /** True when Shizuku granted our app the shell (uid 2000) permission. */
    fun isPermissionGranted(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        Log.w("$TAG checkSelfPermission failed: $e")
        false
    }

    /** Shows the Shizuku permission dialog. Returns false when Shizuku is not running. */
    fun requestPermission(): Boolean = try {
        Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
        true
    } catch (e: Throwable) {
        Log.w("$TAG requestPermission failed: $e")
        false
    }

    // --- Execution ----------------------------------------------------------------

    /**
     * Runs one command with shell privileges through Shizuku.newProcess and returns its
     * output. Must be called off the main thread.
     */
    fun runCommand(command: String): String = try {
        val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
            ?: return "error: Shizuku.newProcess returned null"
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        // Read stdout/stderr on separate threads: the pipes could otherwise deadlock.
        val outThread = Thread {
            runCatching { process.inputStream.bufferedReader().use { stdout.append(it.readText()) } }
        }
        val errThread = Thread {
            runCatching { process.errorStream.bufferedReader().use { stderr.append(it.readText()) } }
        }
        outThread.start()
        errThread.start()
        val exit = try {
            process.waitFor()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            -1
        }
        outThread.join(5000)
        errThread.join(5000)
        val result = buildString {
            if (stdout.isNotBlank()) append(stdout.toString().trim())
            if (stderr.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append(stderr.toString().trim())
            }
            if (exit != 0) {
                if (isNotEmpty()) append('\n')
                append("[exit $exit]")
            }
        }
        result.ifEmpty { "OK (no output)" }
    } catch (e: Throwable) {
        Log.w("$TAG failed to run [$command]: $e")
        "error: ${e.message ?: e.javaClass.simpleName}"
    }
}
