package org.linphone.core.dns

/**
 * JNI bridge to belle-sip [sal_set_dns_user_hosts_file] (exported from liblinphone.so).
 * Phone-side analog of Docker catalog.hosts — see docs/LIME_DIAL_HANDOFF.md (A2).
 */
internal object CatalogDnsHostsNative {
    init {
        System.loadLibrary("xmobile_catalog_dns")
    }

    external fun nativeSetUserHostsFile(corePtr: Long, path: String): Boolean
}
