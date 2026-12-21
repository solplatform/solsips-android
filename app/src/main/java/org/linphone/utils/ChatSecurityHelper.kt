package org.linphone.utils

import org.linphone.core.Account
import org.linphone.core.ChatRoom
import org.linphone.core.Conference
import org.linphone.core.ConferenceParams
import org.linphone.core.Core
import org.linphone.core.LimeServerDefaults
import org.linphone.core.tools.Log

/**
 * XMobile chat security policy.
 *
 * E2E (LIME X3DH) needs a LIME server URL for the account and a conference factory address.
 * Accounts on domains outside our catalog (a third-party SIP domain, or one of our hosts without
 * catalog entry) have neither, and accounts without a conference factory cannot create a
 * server-side FlexisipChat room at all.
 *
 * We must not refuse to open a conversation in those cases: when E2E is unavailable the room is
 * created **without** encryption (FlexisipChat when the account has a conference factory, a plain
 * 1:1 basic chat otherwise), so messaging keeps working. The fallback is always logged - never
 * silent.
 */
object ChatSecurityHelper {
    private const val TAG = "[Chat Security]"

    /** @return true when E2E was applied, false when the room is created without encryption. */
    @JvmStatic
    fun applySecurityLevel(core: Core, account: Account, params: ConferenceParams): Boolean {
        val e2e = LinphoneUtils.isEndToEndEncryptedChatAvailable(core, account)
        params.securityLevel =
            if (e2e) Conference.SecurityLevel.EndToEnd else Conference.SecurityLevel.None
        val identity = account.params.identityAddress?.asStringUriOnly()
        if (e2e) {
            Log.i("$TAG E2E for [$identity]")
        } else {
            Log.w(
                "$TAG E2E unavailable for [$identity] " +
                    "(lime=[${LimeServerDefaults.resolve(account.params)}] " +
                    "factory=[${account.params.conferenceFactoryAddress}] " +
                    "x3dh=[${core.isLimeX3DhEnabled}]) - creating the chat without encryption"
            )
        }
        return e2e
    }

    /** FlexisipChat rooms are server-side and need a conference factory; otherwise a basic 1:1 chat. */
    @JvmStatic
    fun backendFor(account: Account): ChatRoom.Backend =
        if (account.params.conferenceFactoryAddress != null) {
            ChatRoom.Backend.FlexisipChat
        } else {
            ChatRoom.Backend.Basic
        }
}
