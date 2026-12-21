/*
 * Conference factory URIs for a SIP account:
 *  - conferenceFactoryAddress  → FlexisipChat (group chat, text);
 *  - audioVideoConferenceFactoryAddress → A/V (audio/video) remote conferences.
 * Empty factory URI → sip:conference-factory@<domain>.
 */
package org.linphone.core

object ConferenceFactoryDefaults {
    const val LOCAL_PART = "conference-factory"

    fun uriForDomain(domain: String): String {
        val trimmed = domain.trim()
        require(trimmed.isNotEmpty()) { "domain must not be empty" }
        return "sip:$LOCAL_PART@$trimmed"
    }

    fun storedUri(params: AccountParams): String? {
        return params.conferenceFactoryAddress?.asStringUriOnly()
            ?: params.conferenceFactoryUri?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun storedAvUri(params: AccountParams): String? {
        return params.audioVideoConferenceFactoryAddress?.asStringUriOnly()
    }

    fun resolve(uri: String?, domain: String?): String? {
        val trimmed = uri?.trim().orEmpty()
        if (trimmed.isNotEmpty()) return trimmed
        val d = domain?.trim().orEmpty()
        if (d.isEmpty()) return null
        return uriForDomain(d)
    }

    fun resolve(params: AccountParams): String? {
        return resolve(storedUri(params), params.identityAddress?.domain)
    }

    fun resolveAv(params: AccountParams): String? {
        return resolve(storedAvUri(params), params.identityAddress?.domain)
    }

    /**
     * Fill the empty conference factory fields (group chat and A/V) with
     * `sip:conference-factory@<identity-domain>`. Each field is filled independently, so this also
     * upgrades existing accounts that already have the group-chat URI but no A/V URI yet.
     */
    fun applyIfEmpty(core: Core, params: AccountParams): Boolean {
        var changed = false
        val domain = params.identityAddress?.domain?.trim().orEmpty()
        if (domain.isEmpty()) return false
        val address = core.interpretUrl(uriForDomain(domain), false) ?: return false

        if (storedUri(params).isNullOrBlank()) {
            params.conferenceFactoryAddress = address
            changed = true
        }
        if (storedAvUri(params).isNullOrBlank()) {
            params.audioVideoConferenceFactoryAddress = address
            changed = true
        }
        return changed
    }
}
