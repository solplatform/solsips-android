/*
 * Copyright (c) 2026 XMobile
 *
 * Anti-spam store: per-account settings (call filter A/B, silent modes, timeouts)
 * + APP-WIDE blacklist (single set shared by all accounts on the device).
 * Product decision 2026-09: blacklist is per application, not per account.
 */
package org.linphone.antispam

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest

/** Per-account anti-spam behavior settings. Blacklist is app-wide (see SpamSettingsStore). */
data class AntispamSettings(
    val callFilterEnabled: Boolean = true,
    val callFilterStrictMode: Boolean = false, // false = smart screen (A), true = hard reject (B)
    val silentUnknownCallMisses: Boolean = false, // "full hard": no missed-unknown notification either
    val silentUnknownMessages: Boolean = true,
    val deleteUnknownUnreadAfterDays: Int = 30 // 0 = off
) {
    val deleteUnknownUnreadEnabled: Boolean
        get() = deleteUnknownUnreadAfterDays > 0
}

/**
 * Read/write anti-spam settings per account identity (e.g. "100@solsip.com").
 * One encrypted prefs file for all identities; keys are namespaced by identity.
 */
class SpamSettingsStore(private val context: Context) {

    fun settingsFor(identity: String): AntispamSettings {
        val p = prefs()
        val ns = ns(identity)
        return AntispamSettings(
            callFilterEnabled = p.getBoolean("$ns.callFilter", true),
            callFilterStrictMode = p.getBoolean("$ns.callFilterStrict", false),
            silentUnknownCallMisses = p.getBoolean("$ns.silentUnknownMisses", false),
            silentUnknownMessages = p.getBoolean("$ns.silentUnknownMessages", true),
            deleteUnknownUnreadAfterDays = p.getInt("$ns.deleteUnknownUnreadDays", 30)
        )
    }

    fun save(identity: String, settings: AntispamSettings) {
        val p = prefs()
        val ns = ns(identity)
        p.edit()
            .putBoolean("$ns.callFilter", settings.callFilterEnabled)
            .putBoolean("$ns.callFilterStrict", settings.callFilterStrictMode)
            .putBoolean("$ns.silentUnknownMisses", settings.silentUnknownCallMisses)
            .putBoolean("$ns.silentUnknownMessages", settings.silentUnknownMessages)
            .putInt("$ns.deleteUnknownUnreadDays", settings.deleteUnknownUnreadAfterDays)
            .apply()
    }

    /** App-wide blacklist (all accounts). */
    fun blacklist(): Set<String> {
        val p = prefs()
        migrateLegacyBlacklists(p)
        return p.getStringSet(GLOBAL_BLACKLIST_KEY, emptySet()).orEmpty()
    }

    fun addToBlacklist(value: String) {
        val p = prefs()
        migrateLegacyBlacklists(p)
        val current = p.getStringSet(GLOBAL_BLACKLIST_KEY, emptySet()).orEmpty()
        p.edit().putStringSet(GLOBAL_BLACKLIST_KEY, current + SpamClassifier.normalize(value)).apply()
        BlacklistChangeNotifier.notifyChanged()
    }

    fun removeFromBlacklist(value: String) {
        val p = prefs()
        migrateLegacyBlacklists(p)
        val normalized = SpamClassifier.normalize(value)
        val current = p.getStringSet(GLOBAL_BLACKLIST_KEY, emptySet()).orEmpty()
        p.edit().putStringSet(GLOBAL_BLACKLIST_KEY, current - normalized).apply()
        BlacklistChangeNotifier.notifyChanged()
    }

    private fun migrateLegacyBlacklists(p: SharedPreferences) {
        val legacy = p.all.filterKeys { it.endsWith(".blacklist") && it != GLOBAL_BLACKLIST_KEY }
        if (legacy.isEmpty()) return

        val merged = p.getStringSet(GLOBAL_BLACKLIST_KEY, emptySet()).orEmpty().toMutableSet()
        val editor = p.edit()
        legacy.forEach { (key, value) ->
            (value as? Set<*>)?.forEach { entry ->
                merged.add(SpamClassifier.normalize(entry.toString()))
            }
            editor.remove(key)
        }
        editor.putStringSet(GLOBAL_BLACKLIST_KEY, merged).apply()
    }

    private fun ns(identity: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(identity.lowercase().toByteArray())
            .joinToString("") { "%02x".format(it) }
        return digest.take(20)
    }

    private fun prefs(): SharedPreferences {
        synchronized(companionObject) {
            cachedPrefs?.let { return it }
            val masterKey = MasterKey.Builder(context, MasterKey.DEFAULT_MASTER_KEY_ALIAS)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val created = EncryptedSharedPreferences.create(
                context,
                "xmobile_antispam",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            cachedPrefs = created
            return created
        }
    }

    companion object {
        const val BLACKLIST_MARKER = "🚫"
        private const val GLOBAL_BLACKLIST_KEY = "global.blacklist"

        @Volatile
        private var cachedPrefs: SharedPreferences? = null
        private val companionObject = Any()
    }
}
