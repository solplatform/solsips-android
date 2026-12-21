/*
 * STUN + TURN (Coturn on the same host as catalog primary_external_ip, UDP 3478).
 * No client-side TURN credentials — coturn runs without lt-cred-mech (lab / exchange network).
 */
package org.linphone.core

import androidx.annotation.WorkerThread
import org.linphone.core.tools.Log

object NatPolicyDefaults {
    private const val TAG = "[Nat Policy]"

    /**
     * STUN host is always written, ICE stays on. TURN is enabled **only** when the caller passes
     * `turnEnabled=true` (catalog `turn_enabled`) and the host is non-empty: domains outside the
     * catalog must never get TURN — see DomainCatalogController.syncNatPolicyForAccount().
     */
    @WorkerThread
    fun apply(core: Core, natPolicy: NatPolicy, stunHost: String, turnEnabled: Boolean) {
        val host = stunHost.trim()
        // STUN/TURN share the same Coturn host (stunServer doubles as the TURN relay server in
        // liblinphone when isTurnEnabled=true), so no separate relayServer field exists.
        natPolicy.stunServer = host
        natPolicy.isStunEnabled = host.isNotEmpty()
        natPolicy.isIceEnabled = true
        natPolicy.isTurnEnabled = host.isNotEmpty() && turnEnabled
        natPolicy.stunServerUsername = ""
        clearTurnAuthInfo(core)
        Log.i(
            "$TAG STUN/TURN host=[$host] ICE on, TURN ${if (natPolicy.isTurnEnabled) "on" else "off (P2P-only, catalog turn_enabled=false)"}, no client credentials"
        )
    }

    @WorkerThread
    fun clearTurnAuthInfo(core: Core) {
        core.authInfoList.toList().forEach { info ->
            if (info.username == LEGACY_TURN_USERNAME) {
                core.removeAuthInfo(info)
            }
        }
    }

    private const val LEGACY_TURN_USERNAME = "xmobile"
}
