package org.linphone.core

import android.content.Context
import android.content.SharedPreferences
import org.linphone.core.tools.Log
import java.util.Locale

/**
 * On-device mirror of SIP digest passwords, keyed by `username@domain`.
 *
 * Linphone persists AuthInfo into the core config file (`.linphonerc`, sections
 * `[auth_info_N]`). If that config is rewritten while AuthInfo was not in memory
 * (reinstall churn, account edit/removal, factory reset of the rc), the sections
 * disappear and every cold start (e.g. FCM push wake) asks the user for the
 * password again — REGISTER fails in background and incoming calls get 408.
 *
 * This store keeps one copy of the cleartext password per identity in app-private
 * preferences (same trust domain as the existing `store_ha1_passwd=0` cleartext
 * in `.linphonerc`, which the app needs for Admin API Basic Auth). On startup,
 * [CoreContext.ensureAccountScopedAuthInfos] restores a missing AuthInfo from here.
 *
 * Keys are never exposed in UI; entries are removed when their account is removed.
 */
object SipCredentialMirror {
    private const val TAG = "[Credential Mirror]"
    private const val PREFS_NAME = "sip_credential_mirror"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun key(username: String, domain: String): String =
        "${username.trim()}@${domain.trim()}".lowercase(Locale.US)

    /** Persist (or refresh) the cleartext password of a SIP identity. */
    fun store(context: Context, username: String, domain: String, password: String) {
        if (username.isBlank() || domain.isBlank() || password.isBlank()) return
        val k = key(username, domain)
        prefs(context).edit().putString(k, password).apply()
        Log.i("$TAG Stored mirror credential for [$k]")
    }

    /** Read the stored password, if any. */
    fun load(context: Context, username: String, domain: String): String? {
        if (username.isBlank() || domain.isBlank()) return null
        return prefs(context).getString(key(username, domain), null)
    }

    /** Drop the mirror entry when its account is deleted. */
    fun remove(context: Context, username: String, domain: String) {
        if (username.isBlank() || domain.isBlank()) return
        val k = key(username, domain)
        prefs(context).edit().remove(k).apply()
        Log.i("$TAG Removed mirror credential for [$k]")
    }
}
