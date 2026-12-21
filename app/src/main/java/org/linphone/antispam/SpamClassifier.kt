/*
 * Copyright (c) 2026 XMobile
 *
 * Pure classification helpers for anti-spam. Storage lives in SpamSettingsStore;
 * integration points are the call/message listeners (see docs/ANTISPAM_CLIENT.md).
 *
 * Verdicts follow docs/ANTISPAM_ARCHITECTURE.md §3/§4:
 *   BLOCKED | TRUSTED | UNKNOWN_VERIFIED | UNKNOWN.
 * Order: blacklist -> contacts -> server tag (P-XMobile-Verified) -> defaults.
 */
package org.linphone.antispam

object SpamClassifier {

    enum class CallDecision { BLOCKED, TRUSTED, UNKNOWN_VERIFIED, UNKNOWN }

    enum class MessageHandling { BLOCKED, SILENT_UNKNOWN, NORMAL }

    /** Normalizes a SIP AOR or phone to a comparable key: scheme stripped, lowercase, params dropped. */
    fun normalize(value: String): String {
        var v = value.trim()
        if (v.startsWith("sip:", ignoreCase = true)) v = v.substring(4)
        val idx = v.indexOf(';')
        if (idx >= 0) v = v.substring(0, idx)
        return v.lowercase()
    }

    fun isBlacklisted(value: String, blacklist: Set<String>): Boolean {
        val normalized = normalize(value)
        return blacklist.any { normalize(it) == normalized }
    }

    /**
     * Single source of truth for the incoming-call verdict.
     *
     * @param isBlacklisted caller is in the blacklist (always BLOCKED).
     * @param isInContacts caller matches a saved contact (TRUSTED).
     * @param isServerVerified server tagged the request P-XMobile-Verified: verified.
     * @param settings per-account anti-spam settings.
     */
    fun classifyCall(
        isBlacklisted: Boolean,
        isInContacts: Boolean,
        isServerVerified: Boolean,
        settings: AntispamSettings
    ): CallDecision {
        if (isBlacklisted) return CallDecision.BLOCKED
        if (isInContacts || !settings.callFilterEnabled) return CallDecision.TRUSTED
        // Не из записной книжки и фильтр звонков включён.
        if (isServerVerified) return CallDecision.UNKNOWN_VERIFIED
        // Режим A (умный экран) — звонит, но помечается; B (жёсткий) — авто-отказ.
        return if (settings.callFilterStrictMode) CallDecision.BLOCKED else CallDecision.UNKNOWN
    }

    fun classifyMessage(
        isBlacklisted: Boolean,
        isInContacts: Boolean,
        settings: AntispamSettings
    ): MessageHandling {
        if (isBlacklisted) return MessageHandling.BLOCKED
        if (isInContacts || !settings.silentUnknownMessages) return MessageHandling.NORMAL
        return MessageHandling.SILENT_UNKNOWN
    }
}
