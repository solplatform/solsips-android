/*
 * FlexisipChat create: logging, validation, failure diagnosis (1:1 and group).
 * No silent domain/proxy rewrites — see docs/NO_HACKS.md.
 */
package org.linphone.utils

import org.linphone.contacts.getInvitableSipAddresses
import org.linphone.contacts.getListOfSipAddresses
import org.linphone.core.Account
import org.linphone.core.Address
import org.linphone.core.ChatRoom
import org.linphone.core.Core
import org.linphone.core.Friend
import org.linphone.core.Reason
import org.linphone.core.tools.Log

object GroupChatCreateHelper {
    private const val TAG = "[Group Chat Create]"

    data class PendingCreate(
        val subject: String,
        val accountUri: String,
        val factoryUri: String?,
        val participantUris: List<String>
    )

    data class CreateFailure(
        val logLine: String,
        val userMessage: String
    )

    @JvmStatic
    fun logCreateStart(
        subject: String,
        account: Account,
        participants: List<Address>
    ): PendingCreate {
        val pending = PendingCreate(
            subject = subject,
            accountUri = account.params.identityAddress?.asStringUriOnly().orEmpty(),
            factoryUri = account.params.conferenceFactoryAddress?.asStringUriOnly(),
            participantUris = participants.map { it.asStringUriOnly() }
        )
        Log.i(
            "$TAG START subject=[$subject] account=[${pending.accountUri}] " +
                "factory=[${pending.factoryUri}] participants=${pending.participantUris}"
        )
        return pending
    }

    /**
     * Block create when the picked URI contradicts known device identities (stale card SIP).
     * Does not rewrite addresses — returns a visible error for the user.
     */
    @JvmStatic
    fun validateParticipantsBeforeCreate(
        participants: List<Address>,
        lookupFriend: (Address) -> Friend?
    ): CreateFailure? {
        for (participant in participants) {
            val friend = lookupFriend(participant) ?: continue
            val invitable = friend.getInvitableSipAddresses()
            if (invitable.isEmpty()) continue

            val username = participant.username?.trim().orEmpty()
            val domain = participant.domain?.trim().orEmpty()
            val picked = participant.asStringUriOnly()
            val deviceIdentities = friend.devices.map { device ->
                device.address.clone().also { it.clean() }
            }

            if (deviceIdentities.isNotEmpty() && username.isNotEmpty()) {
                val onDevice = deviceIdentities.any { sameIdentity(it, participant) }
                if (!onDevice) {
                    val sameUserDevices = deviceIdentities.filter { it.username == username }
                    if (sameUserDevices.isNotEmpty()) {
                        val alternatives = sameUserDevices.joinToString { it.asStringUriOnly() }
                        val logLine =
                            "Participant [$picked] is not a subscribed device for [${friend.name}]: " +
                                "devices=$alternatives"
                        val userMessage =
                            "Участник $username не зарегистрирован как $picked. " +
                                "Онлайн как $alternatives — выберите этот SIP."
                        Log.e("$TAG $logLine")
                        return CreateFailure(logLine, userMessage)
                    }
                }
            }

            val sameUserInvitable = invitable.filter {
                username.isNotEmpty() && it.username == username
            }
            if (sameUserInvitable.size > 1) {
                val cardAddresses = friend.getListOfSipAddresses()
                val pickedFromCard = cardAddresses.any { sameIdentity(it, participant) }
                val alternatives = sameUserInvitable.filter { !sameIdentity(it, participant) }
                val onDevice = deviceIdentities.any { sameIdentity(it, participant) }
                if (pickedFromCard && alternatives.isNotEmpty() && !onDevice) {
                    val altStr = alternatives.joinToString { it.asStringUriOnly() }
                    val logLine =
                        "Participant [$picked] is likely stale card SIP for [${friend.name}]: " +
                            "alternatives=$altStr"
                    val userMessage =
                        "Участник $username не зарегистрирован на $domain. " +
                            "Выберите $altStr."
                    Log.e("$TAG $logLine")
                    return CreateFailure(logLine, userMessage)
                }
            }

            val matchesInvitable = invitable.any { sameIdentity(it, participant) }
            if (matchesInvitable) continue

            val deviceHits = invitable.filter {
                username.isNotEmpty() && it.username == username
            }
            if (deviceHits.isEmpty()) continue

            val alternatives = deviceHits.joinToString { it.asStringUriOnly() }
            val logLine =
                "Participant [$picked] is not among invitable SIP URIs for [${friend.name}]: " +
                    "invitable=$alternatives"
            val userMessage =
                "Участник $username: выбран [$picked], " +
                    "но зарегистрирован как $alternatives. Выберите SIP из списка."
            Log.e("$TAG $logLine")
            return CreateFailure(logLine, userMessage)
        }
        return null
    }

    @JvmStatic
    fun diagnoseFailure(
        pending: PendingCreate?,
        chatRoom: ChatRoom?,
        trigger: String,
        core: Core? = null,
        lookupFriend: ((Address) -> Friend?)? = null
    ): CreateFailure {
        val call = chatRoom?.call
        val errorInfo = call?.errorInfo
        val sipCode = errorInfo?.protocolCode?.takeIf { it > 0 }
        val sipPhrase = errorInfo?.phrase?.trim().orEmpty()
        val reason = errorInfo?.reason

        val base = buildString {
            append("FAILED trigger=[$trigger]")
            pending?.let {
                append(" subject=[${it.subject}] account=[${it.accountUri}]")
                append(" participants=${it.participantUris}")
            }
            chatRoom?.let {
                append(" room=[${LinphoneUtils.getConversationId(it)}] state=[${it.state}]")
            }
            if (call != null) {
                append(" callState=[${call.state}]")
            }
            if (sipCode != null) {
                append(" sip=[$sipCode]")
            }
            if (sipPhrase.isNotEmpty()) {
                append(" phrase=[$sipPhrase]")
            }
            if (reason != null && reason != Reason.None) {
                append(" reason=[$reason]")
            }
        }
        Log.e("$TAG $base")

        val participantUris = pending?.participantUris.orEmpty()
        val registrationHint = explainParticipantRegistrationIssues(
            participantUris,
            core,
            lookupFriend
        )

        val likelyServerReject = sipCode == 488 ||
            reason == Reason.NotAcceptable ||
            trigger.contains("TerminationPending", ignoreCase = true) ||
            trigger.contains("CreationFailed", ignoreCase = true)

        val userMessage = when {
            registrationHint != null && likelyServerReject -> {
                "Не удалось создать группу.\n$registrationHint"
            }
            sipCode == 488 || reason == Reason.NotAcceptable -> {
                if (participantUris.isNotEmpty()) {
                    "Сервер отклонил группу: участник не зарегистрирован или неверный домен SIP " +
                        "(${participantUris.joinToString()})."
                } else {
                    "Сервер отклонил создание группы (488 Not Acceptable)."
                }
            }
            sipCode == 603 || reason == Reason.Declined -> {
                "Сервер отклонил запрос (603 Decline)."
            }
            trigger.contains("TerminationPending", ignoreCase = true) -> {
                if (registrationHint != null) {
                    "Не удалось создать группу.\n$registrationHint"
                } else if (participantUris.isNotEmpty()) {
                    "Не удалось создать группу: сервер не подтвердил участников " +
                        "(${participantUris.joinToString()}). Проверьте SIP и регистрацию."
                } else {
                    "Не удалось создать группу: таймаут ответа сервера."
                }
            }
            sipCode != null && sipPhrase.isNotEmpty() -> {
                "Не удалось создать группу: SIP $sipCode $sipPhrase"
            }
            registrationHint != null -> {
                "Не удалось создать группу.\n$registrationHint"
            }
            else -> {
                "Не удалось создать группу. Проверьте SIP участников и регистрацию на сервере."
            }
        }
        return CreateFailure(base, userMessage)
    }

    private fun explainParticipantRegistrationIssues(
        participantUris: List<String>,
        core: Core?,
        lookupFriend: ((Address) -> Friend?)?
    ): String? {
        if (participantUris.isEmpty()) return null
        val issues = mutableListOf<String>()
        for (uri in participantUris) {
            val addr = core?.interpretUrl(uri, false)?.also { it.clean() } ?: continue
            val domain = addr.domain?.trim().orEmpty()
            val user = addr.username?.trim().orEmpty()
            if (domain.isEmpty() || user.isEmpty()) continue

            val friend = lookupFriend?.invoke(addr)
            if (friend != null) {
                val devices = friend.devices.map { it.address.clone().also { a -> a.clean() } }
                if (devices.isNotEmpty()) {
                    val onDevice = devices.any { sameIdentity(it, addr) }
                    if (!onDevice) {
                        val registered = devices.joinToString { it.asStringUriOnly() }
                        issues.add(
                            "$uri — нет регистрации на $domain. Абонент онлайн как $registered."
                        )
                        continue
                    }
                }

                val invitable = friend.getInvitableSipAddresses()
                val sameUser = invitable.filter { it.username == user }
                val alternatives = sameUser.filter { !sameIdentity(it, addr) }
                val cardAddresses = friend.getListOfSipAddresses()
                val pickedFromCard = cardAddresses.any { sameIdentity(it, addr) }
                if (alternatives.isNotEmpty() && pickedFromCard) {
                    val altStr = alternatives.joinToString { it.asStringUriOnly() }
                    issues.add(
                        "$uri — нет регистрации на $domain. Выберите $altStr."
                    )
                    continue
                }
            }

            issues.add("$uri — нет регистрации SIP на домене $domain.")
        }
        if (issues.isEmpty()) return null
        return issues.joinToString("\n")
    }

    private fun sameIdentity(a: Address, b: Address): Boolean {
        val userA = a.username?.trim().orEmpty()
        val userB = b.username?.trim().orEmpty()
        if (userA.isEmpty() || userB.isEmpty() || userA != userB) return false
        return a.domain.equals(b.domain, ignoreCase = true)
    }
}
