package org.linphone.core

import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.tools.Log

/**
 * Приём журналов отладки («Помощь» → «Устранение неполадок» → «Поделиться логами»).
 *
 * Ядро отправляет собранные журналы HTTP(S)-запросом на `core.logCollectionUploadServerUrl`.
 * По умолчанию у upstream там серверы linphone.org — нам это не подходит: приложение не должно
 * отдавать отладочные журналы на чужой сервер.
 *
 * Используем **наш** file-transfer приёмник из каталога (`file_transfer_server_url` домена,
 * например `https://solsip.com/file-transfer/hft.php`): он уже поднимает `hft.php`, который
 * авторизует загрузку digest-паролем SIP-аккаунта из той же БД `xmobile_sip`
 * (`DIGEST_AUTH=true`, `AUTH_DB_NAME=xmobile_sip`, см. `/etc/xmobile-file-transfer/hft-server.conf`
 * на сервере) и складывает файлы в `/var/opt/belledonne-communications/flexisip-http-file-transfer-tmp/`.
 *
 * Адреса linphone.org вычищаются — журналы уходят только к нам (см. docs/NO_HACKS.md).
 */
object LogCollectionDefaults {
    private const val TAG = "[Log Collection Defaults]"

    fun isUpstreamLinphoneUrl(url: String?): Boolean = url.orEmpty().contains("linphone.org")

    /** Убирает адрес linphone.org, чтобы журналы не ушли на чужой сервер. Возвращает true, если чистили. */
    fun sanitizeUpstreamUrl(core: Core): Boolean {
        val current = core.logCollectionUploadServerUrl
        if (!isUpstreamLinphoneUrl(current)) return false
        Log.w("$TAG Clearing upstream logs upload URL [$current]")
        core.logCollectionUploadServerUrl = ""
        return true
    }

    /**
     * Ставит наш приёмник для домена аккаунта (URL берём из каталога). Возвращает true, если изменили.
     */
    fun ensureRuntimeForAccount(core: Core, account: Account): Boolean {
        val domain = account.params.identityAddress?.domain?.trim().orEmpty()
        if (domain.isEmpty()) return false
        val entry = DomainCatalogController.loadEntry(domain) ?: return false
        val url = entry.fileTransferServerUrl.trim()
        if (url.isEmpty()) return false
        if (core.logCollectionUploadServerUrl == url) return false
        Log.i("$TAG Setting logs upload URL to [$url] (domain=[$domain])")
        core.logCollectionUploadServerUrl = url
        return true
    }
}
