package org.linphone.core.admin

/**
 * Credentials (login / password / domain) created or changed in the "Admin" screen during the
 * current app session.
 *
 * Neither the admin API nor the SIP database ever returns passwords, so the only moment a password
 * can be shown or shared is right after it was set. Keeping them here (in memory, for the whole
 * process lifetime) lets the admin screen offer "Share" again after leaving and re-entering the
 * screen, including for several accounts.
 *
 * Nothing is persisted: once the app process is gone, so are the passwords.
 */
object AdminSessionCredentials {
    data class Credentials(val login: String, val password: String, val domain: String)

    private val credentials = mutableMapOf<String, Credentials>()

    @Synchronized
    fun remember(login: String, password: String, domain: String) {
        val trimmedLogin = login.trim()
        val trimmedDomain = domain.trim()
        if (trimmedLogin.isEmpty() || password.isEmpty() || trimmedDomain.isEmpty()) return
        credentials[normalize("$trimmedLogin@$trimmedDomain")] =
            Credentials(trimmedLogin, password, trimmedDomain)
    }

    /** [identity] may be `login@domain` or `sip:login@domain`. */
    @Synchronized
    fun forIdentity(identity: String): Credentials? = credentials[normalize(identity)]

    private fun normalize(identityOrLogin: String): String =
        identityOrLogin.removePrefix("sip:").trim().lowercase()
}
