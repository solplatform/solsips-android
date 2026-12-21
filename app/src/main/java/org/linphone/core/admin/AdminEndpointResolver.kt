package org.linphone.core.admin

import org.linphone.core.dns.DomainCatalogEntry

/**
 * Admin endpoint для любого SIP-домена.
 *
 * Правило (см. docs в xmobile-dns / xmobile-admin):
 *  - для **обычных/публичных** доменов (sip.xdexboard.com и т.п.) НЕ обращаемся к
 *    `domain_records`: URL всегда по умолчанию `https://{domain}:8092`, DNS системный.
 *  - для наших каталоговых доменов (solsip.com) тот же URL по умолчанию, но TCP-диал
 *    идёт на IP из каталога (`primary_external_ip`), т.к. у таких доменов нет публичного DNS.
 *  - никаких лимитов пользователей для обычных доменов — `domain_records` их не содержит.
 */
object AdminEndpointResolver {
    /** Базовый URL по умолчанию — без обращения к каталогу. */
    fun baseUrlFor(domain: String): String =
        "https://${domain.trim().trimEnd('/')}:8092"

    /** IP для TCP-диала только если домен есть в нашем каталоге; иначе пусто = системный DNS. */
    fun dialHost(entry: DomainCatalogEntry?): String =
        entry?.primaryExternalIp?.trim().orEmpty()
            .ifBlank { entry?.primaryInternalIp?.trim().orEmpty() }

    fun forAccount(domain: String, entry: DomainCatalogEntry?): AdminApiClient.Endpoint =
        AdminApiClient.Endpoint(baseUrl = baseUrlFor(domain), connectHost = dialHost(entry))
}
