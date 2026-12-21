/*
 * User-dismissed FlexisipChat rooms: hide from UI and purge from Core on restart
 * when the server NOTIFY recreates orphan conferences.
 *
 * Dismissal is keyed by the exact server conversation (conf-id), never by peer or subject:
 * server chatrooms keep a stable conf-id, so a brand-new chat with the same peer (or a
 * re-created group) gets a fresh conf-id and must not be pre-dismissed by an old entry.
 */
package org.linphone.utils

import android.content.Context
import androidx.annotation.WorkerThread
import org.linphone.core.Address
import org.linphone.core.ChatRoom
import org.linphone.core.Core
import org.linphone.core.tools.Log

object DismissedChatRoomStore {
    private const val TAG = "[Dismissed Chat]"
    private const val PREFS = "dismissed_chat_rooms"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @WorkerThread
    fun remember(chatRoom: ChatRoom) {
        val key = dismissKey(chatRoom)
        if (key.isEmpty()) return
        prefs(org.linphone.LinphoneApplication.coreContext.context)
            .edit()
            .putBoolean(key, true)
            .apply()
        Log.i("$TAG remembered dismiss [$key]")
    }

    @WorkerThread
    fun isDismissed(chatRoom: ChatRoom): Boolean {
        val key = dismissKey(chatRoom)
        if (key.isEmpty()) return false
        return prefs(org.linphone.LinphoneApplication.coreContext.context)
            .getBoolean(key, false)
    }

    @WorkerThread
    fun dismissKey(chatRoom: ChatRoom): String {
        val identity = chatRoom.account?.params?.identityAddress?.asStringUriOnly()?.trim().orEmpty()
        if (identity.isEmpty()) return ""
        return "$identity|${conversationKey(chatRoom)}"
    }

    @WorkerThread
    private fun conversationKey(chatRoom: ChatRoom): String {
        // FlexisipChat rooms (1:1 and group) are hosted on a conference focus with a stable
        // conf-id — dismiss the exact conversation only.
        val peer = chatRoom.peerAddress
        if (LinphoneUtils.isConferenceFocusAddress(peer)) {
            val confId = peer.getUriParam("conf-id")?.trim().orEmpty()
            val domain = peer.domain?.trim().orEmpty()
            if (confId.isNotEmpty() && domain.isNotEmpty()) {
                return "conf:$domain:$confId"
            }
        }
        // Basic (non-server) chatrooms only fall back to peer/subject keys.
        if (!LinphoneUtils.isChatRoomAGroup(chatRoom)) {
            val remote = LinphoneUtils.resolveOneToOneRemoteAddress(chatRoom)
            if (remote != null && !LinphoneUtils.isConferenceFocusAddress(remote)) {
                return peerKey(remote)
            }
        }
        val subject = chatRoom.subjectUtf8?.trim().orEmpty()
        if (subject.isNotEmpty()) return "group:$subject"
        return peer?.let { peerKey(it) }.orEmpty()
    }

    private fun peerKey(remote: Address): String {
        val user = remote.username?.trim().orEmpty()
        val domain = remote.domain?.trim().orEmpty()
        if (user.isEmpty() || domain.isEmpty()) return remote.asStringUriOnly()
        return "peer:${user.lowercase()}@${domain.lowercase()}"
    }

    /** Drop dismissed rooms still in Core DB (server NOTIFY may recreate them on REGISTER). */
    @WorkerThread
    fun purgeFromCore(core: Core) {
        for (account in core.accountList) {
            val rooms = account.chatRooms.toList()
            for (room in rooms) {
                if (!isDismissed(room)) continue
                Log.i(
                    "$TAG purging dismissed room from core [${dismissKey(room)}] " +
                        "state=[${room.state}]"
                )
                room.core.deleteChatRoom(room)
            }
        }
    }
}
