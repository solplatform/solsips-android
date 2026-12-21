package org.linphone.antispam

import androidx.annotation.WorkerThread
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.core.Core
import org.linphone.core.tools.Log
import java.util.Collections

/**
 * Periodically deletes unread incoming messages of "not in contacts" conversations
 * once they are older than the account anti-spam setting [SpamSettings.deleteUnknownUnreadAfterDays]
 * (0 = disabled).
 */
object UnknownMessagesAutoDelete {
    private const val TAG = "[Unknown Messages Auto-delete]"

    // Identifiers of chat rooms deleted by the auto-cleanup: when the resulting
    // State.Deleted reaches the conversations list we must not show any toast.
    private val silentlyDeletedChatRooms = Collections.synchronizedSet(mutableSetOf<String>())

    fun markChatRoomDeletedSilently(identifier: String) {
        silentlyDeletedChatRooms.add(identifier)
    }

    fun consumeSilentlyDeleted(identifier: String): Boolean {
        return silentlyDeletedChatRooms.remove(identifier)
    }

    @WorkerThread
    fun runIfEnabled(core: Core) {
        val now = System.currentTimeMillis()
        var deleted = 0
        var deletedRooms = 0

        // Проходим по всем аккаунтам устройства: правило «удалять непрочитанные
        // от незнакомых» привязано к аккаунту-получателю, а не к «выбранному».
        for (account in core.accountList) {
            val identity = account.params.identityAddress?.asStringUriOnly().orEmpty()
            if (identity.isEmpty()) continue

            val settings = SpamSettingsStore(coreContext.context).settingsFor(identity)
            val days = settings.deleteUnknownUnreadAfterDays
            if (days <= 0) continue

            val cutoffMs = now - days * 86_400_000L
            for (chatRoom in account.chatRooms.orEmpty()) {
                if (chatRoom.unreadMessagesCount == 0) continue
                if (!UnknownConversationClassifier.isNotFromContacts(chatRoom)) continue

                for (message in chatRoom.unreadHistory) {
                    if (message.isOutgoing || message.isRead) continue
                    val messageTimeMs = message.time * 1000L
                    if (messageTimeMs <= 0L) continue
                    if (messageTimeMs < cutoffMs) {
                        chatRoom.deleteMessage(message)
                        deleted++
                    }
                }

                // A conversation which only contained expired unread messages should disappear
                // entirely instead of leaving an empty row / stale unread badge behind.
                if (chatRoom.lastMessageInHistory == null) {
                    markChatRoomDeletedSilently(chatRoom.identifier.orEmpty())
                    chatRoom.core.deleteChatRoom(chatRoom)
                    deletedRooms++
                }
            }
        }

        if (deleted > 0 || deletedRooms > 0) {
            Log.i("$TAG Auto-deleted [$deleted] expired unread message(s) and [$deletedRooms] chat room(s)")
        }
    }
}
