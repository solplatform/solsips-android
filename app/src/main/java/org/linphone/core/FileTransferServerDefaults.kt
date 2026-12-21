/*
 * HTTP file transfer server URL from domain catalog (per active account).
 */
package org.linphone.core

import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.dns.DomainCatalogEntry
import org.linphone.core.tools.Log

object FileTransferServerDefaults {
    private const val TAG = "[File Transfer Defaults]"

    fun ensureRuntimeForAccount(core: Core, account: Account): Boolean {
        val domain = account.params.identityAddress?.domain?.trim().orEmpty()
        val entry = DomainCatalogController.loadEntry(domain) ?: return false
        return syncCoreRuntimeUrl(core, entry)
    }

    fun syncCoreRuntimeUrl(core: Core, entry: DomainCatalogEntry): Boolean {
        val current = core.fileTransferServer?.trim().orEmpty()
        val stale = current.isNotEmpty() &&
            FileTransferEndpointResolver.isStaleNonCatalogUrl(current)
        if (current.isNotEmpty() &&
            !stale &&
            !FileTransferEndpointResolver.isCatalogManagedUrl(current, entry)
        ) {
            return false
        }
        val reachable = FileTransferEndpointResolver.buildReachableUrl(entry) ?: return false
        if (current.equals(reachable, ignoreCase = true)) return false
        core.fileTransferServer = reachable
        Log.i(
            "$TAG core file transfer URL → [$reachable] (was " +
                "[${if (current.isEmpty()) "<empty>" else current}])" +
                (if (stale) " — legacy non-catalog URL replaced by catalog" else "")
        )
        return true
    }

    /** Clear Belledonne upstream defaults so catalog can own the URL. */
    fun sanitizeUpstreamUrl(core: Core): Boolean {
        val current = core.fileTransferServer?.trim().orEmpty()
        if (!FileTransferEndpointResolver.isUpstreamLinphoneUrl(current)) return false
        core.fileTransferServer = ""
        Log.i("$TAG cleared upstream Linphone file transfer URL (was [$current])")
        return true
    }
}
