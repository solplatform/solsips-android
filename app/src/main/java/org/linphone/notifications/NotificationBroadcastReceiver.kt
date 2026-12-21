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
package org.linphone.notifications

import android.app.NotificationManager
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.core.Address
import org.linphone.core.AudioDevice
import org.linphone.core.ConferenceParams
import org.linphone.core.tools.Log
import org.linphone.telecom.RedirectionHandler
import org.linphone.utils.AudioUtils

class NotificationBroadcastReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "[Notification Broadcast Receiver]"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val notificationId = intent.getIntExtra(NotificationsManager.INTENT_NOTIF_ID, 0)
        val action = intent.action
        Log.i("$TAG Got notification broadcast for ID [$notificationId] with action [$action]")

        // Wait for coreContext to be ready to handle intent
        while (!coreContext.isReady()) {
            Thread.sleep(50)
        }

        if (
            action == NotificationsManager.INTENT_ANSWER_CALL_NOTIF_ACTION ||
            action == NotificationsManager.INTENT_HANGUP_CALL_NOTIF_ACTION ||
            action == NotificationsManager.INTENT_TOGGLE_SPEAKER_CALL_NOTIF_ACTION ||
            action == NotificationsManager.INTENT_BLACKLIST_CALL_NOTIF_ACTION
        ) {
            handleCallIntent(intent, notificationId, action)
        } else if (
            action == NotificationsManager.INTENT_ADD_UNKNOWN_CONTACT_NOTIF_ACTION ||
            action == NotificationsManager.INTENT_BLACKLIST_MISSED_NOTIF_ACTION
        ) {
            handleUnknownMissedIntent(intent)
        } else if (
            action == NotificationsManager.INTENT_REPLY_MESSAGE_NOTIF_ACTION ||
            action == NotificationsManager.INTENT_MARK_MESSAGE_AS_READ_NOTIF_ACTION
        ) {
            handleChatIntent(context, intent, notificationId, action)
        } else if (
            action == NotificationsManager.INTENT_ALLOW_CALL_REDIRECTION_ACTION ||
            action == NotificationsManager.INTENT_DENY_CALL_REDIRECTION_ACTION
        ) {
            handleCallRedirectionIntent(action)
        }
    }

    private fun handleCallIntent(intent: Intent, notificationId: Int, action: String) {
        val remoteSipUri = intent.getStringExtra(NotificationsManager.INTENT_REMOTE_SIP_URI)
        if (remoteSipUri == null) {
            Log.e("$TAG Remote SIP address is null for call notification ID [$notificationId]")
            return
        }

        coreContext.postOnCoreThread { core ->
            val call = core.calls.find {
                it.remoteAddress.asStringUriOnly() == remoteSipUri
            }
            if (call == null) {
                Log.e("$TAG Couldn't find call from remote address [$remoteSipUri]")
            } else {
                when (action) {
                    NotificationsManager.INTENT_ANSWER_CALL_NOTIF_ACTION -> {
                        Log.i("$TAG Answering call with remote address [$remoteSipUri]")
                        coreContext.answerCall(call)
                    }
                    NotificationsManager.INTENT_HANGUP_CALL_NOTIF_ACTION -> {
                        Log.i("$TAG Declining/terminating call with remote address [$remoteSipUri]")
                        coreContext.terminateCall(call)
                    }
                    NotificationsManager.INTENT_TOGGLE_SPEAKER_CALL_NOTIF_ACTION -> {
                        val audioDevice = call.outputAudioDevice
                        val isUsingSpeaker = audioDevice?.type == AudioDevice.Type.Speaker
                        if (isUsingSpeaker) {
                            Log.i("$TAG Routing audio to earpiece for call [$remoteSipUri]")
                            AudioUtils.routeAudioToEarpiece(call)
                        } else {
                            Log.i("$TAG Routing audio to speaker for call [$remoteSipUri]")
                            AudioUtils.routeAudioToSpeaker(call)
                        }
                    }
                    NotificationsManager.INTENT_BLACKLIST_CALL_NOTIF_ACTION -> {
                        Log.i("$TAG Adding [$remoteSipUri] to blacklist and hanging up")
                        val localAddress = call.callLog.toAddress
                        val identity = core.accountList.find {
                            it.params.identityAddress?.weakEqual(localAddress) == true
                        }?.params?.identityAddress?.asStringUriOnly()
                            ?: core.defaultAccount?.params?.identityAddress?.asStringUriOnly().orEmpty()
                        if (identity.isNotEmpty()) {
                            org.linphone.antispam.SpamSettingsStore(coreContext.context).addToBlacklist(
                                remoteSipUri
                            )
                        }
                        coreContext.terminateCall(call)
                    }
                }
            }
        }
    }

    private fun handleUnknownMissedIntent(intent: Intent) {
        val action = intent.action
        val remoteSipUri = intent.getStringExtra(NotificationsManager.INTENT_REMOTE_SIP_URI)
        val identity = intent.getStringExtra(NotificationsManager.INTENT_LOCAL_IDENTITY)
        if (remoteSipUri == null || identity == null) {
            Log.e("$TAG Missing remote or identity for missed-unknown action [$action]")
            return
        }
        val store = org.linphone.antispam.SpamSettingsStore(coreContext.context)
        when (action) {
            NotificationsManager.INTENT_ADD_UNKNOWN_CONTACT_NOTIF_ACTION -> {
                Log.i("$TAG Opening contacts with new-contact form for [$remoteSipUri]")
                org.linphone.utils.PendingAddContactSip.remoteSip = remoteSipUri
                val pending = androidx.navigation.NavDeepLinkBuilder(coreContext.context)
                    .setComponentName(org.linphone.ui.main.MainActivity::class.java)
                    .setGraph(org.linphone.R.navigation.main_nav_graph)
                    .setDestination(org.linphone.R.id.contactsListFragment)
                    .createPendingIntent()
                pending.send()
            }
            NotificationsManager.INTENT_BLACKLIST_MISSED_NOTIF_ACTION -> {
                store.addToBlacklist(remoteSipUri)
                Log.i("$TAG Added [$remoteSipUri] to blacklist")
            }
        }
        coreContext.notificationsManager.dismissMissedUnknownNotification()
    }

    private fun handleCallRedirectionIntent(action: String) {
        when (action) {
            NotificationsManager.INTENT_ALLOW_CALL_REDIRECTION_ACTION -> {
                Log.i("$TAG User allowed GSM call redirection through Linphone, doing it")
                RedirectionHandler.useLinphone = true
                RedirectionHandler.responseLatch?.countDown()
            }

            NotificationsManager.INTENT_DENY_CALL_REDIRECTION_ACTION -> {
                Log.i("$TAG User declined GSM call redirection through Linphone")
                RedirectionHandler.useLinphone = false
                RedirectionHandler.responseLatch?.countDown()
            }
        }
    }

    private fun handleChatIntent(context: Context, intent: Intent, notificationId: Int, action: String) {
        val remoteSipAddress = intent.getStringExtra(NotificationsManager.INTENT_REMOTE_SIP_URI)
        if (remoteSipAddress == null) {
            Log.e("$TAG Remote SIP address is null for notification ID [$notificationId]")
            return
        }
        val localIdentity = intent.getStringExtra(NotificationsManager.INTENT_LOCAL_IDENTITY)
        if (localIdentity == null) {
            Log.e("$TAG Local identity is null for notification ID [$notificationId]")
            return
        }

        val reply = getMessageText(intent)?.toString()
        if (action == NotificationsManager.INTENT_REPLY_MESSAGE_NOTIF_ACTION) {
            if (reply == null) {
                Log.e("$TAG Couldn't get reply text")
                return
            }
        }

        coreContext.postOnCoreThread { core ->
            val remoteAddress = core.interpretUrl(remoteSipAddress, false)
            if (remoteAddress == null) {
                Log.e(
                    "$TAG Couldn't interpret remote address [$remoteSipAddress]"
                )
                return@postOnCoreThread
            }

            val localAddress = core.interpretUrl(localIdentity, false)
            if (localAddress == null) {
                Log.e(
                    "$TAG Couldn't interpret local address [$localIdentity]"
                )
                return@postOnCoreThread
            }

            val params: ConferenceParams? = null
            val room = core.searchChatRoom(
                params,
                localAddress,
                remoteAddress,
                arrayOfNulls<Address>(
                    0
                )
            )
            if (room == null) {
                Log.e(
                    "$TAG Couldn't find conversation for remote address [$remoteSipAddress] and local address [$localIdentity]"
                )
                return@postOnCoreThread
            }

            if (action == NotificationsManager.INTENT_REPLY_MESSAGE_NOTIF_ACTION) {
                val msg = room.createMessageFromUtf8(reply)
                msg.userData = notificationId
                msg.addListener(coreContext.notificationsManager.chatMessageListener)
                msg.send()
                Log.i("$TAG Reply sent for notif id [$notificationId]")
            } else if (action == NotificationsManager.INTENT_MARK_MESSAGE_AS_READ_NOTIF_ACTION) {
                Log.i("$TAG Marking chat room from notification id [$notificationId] as read")
                room.markAsRead()
                if (!coreContext.notificationsManager.dismissChatNotification(room)) {
                    Log.w(
                        "$TAG Notifications Manager failed to cancel notification"
                    )
                    val notificationManager = context.getSystemService(
                        NotificationManager::class.java
                    )
                    notificationManager.cancel(NotificationsManager.CHAT_TAG, notificationId)
                }
            }
        }
    }

    private fun getMessageText(intent: Intent): CharSequence? {
        val remoteInput = RemoteInput.getResultsFromIntent(intent)
        return remoteInput?.getCharSequence(NotificationsManager.KEY_TEXT_REPLY)
    }
}
