package org.linphone.antispam

import android.content.Context

/**
 * App-wide marks for chat senders/rooms that were classified as "not in contacts".
 * Backs the "Не из контактов" treatment (silent messages, later a section/filter).
 */
class UnknownSenderStore(private val context: Context) {

    private val prefs =
        context.getSharedPreferences("xmobile_unknown_senders", Context.MODE_PRIVATE)

    fun markUnknown(value: String) {
        prefs.edit().putBoolean(SpamClassifier.normalize(value), true).apply()
    }

    fun isUnknown(value: String): Boolean {
        return prefs.getBoolean(SpamClassifier.normalize(value), false)
    }

    fun unmark(value: String) {
        prefs.edit().remove(SpamClassifier.normalize(value)).apply()
    }

    /**
     * Explicit per-peer opt-in: keep the peer outside the address book but stop
     * treating messages as silent unknown ("Вернуть уведомления").
     */
    fun markNotificationAllowed(value: String) {
        prefs.edit().putBoolean("${SpamClassifier.normalize(value)}:allowed", true).apply()
    }

    fun isNotificationAllowed(value: String): Boolean {
        return prefs.getBoolean("${SpamClassifier.normalize(value)}:allowed", false)
    }
}
