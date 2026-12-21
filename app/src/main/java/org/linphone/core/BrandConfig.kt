/*
 * Build-time brand identity from Gradle product flavor (brands/<id>/brand.properties).
 */
package org.linphone.core

import org.linphone.BuildConfig

object BrandConfig {
    val brandId: String get() = BuildConfig.BRAND_ID
    val displayName: String get() = BuildConfig.BRAND_DISPLAY_NAME
    val catalogBaseUrl: String get() = BuildConfig.BRAND_CATALOG_BASE_URL
    val catalogRootCaAsset: String get() = BuildConfig.BRAND_CATALOG_CA_ASSET
    val defaultSipTransport: String get() = BuildConfig.BRAND_DEFAULT_SIP_TRANSPORT
    val installUrl: String get() = BuildConfig.BRAND_INSTALL_URL

    /** GitHub-репозиторий в формате owner/repo для проверки версий через GitHub API. */
    val githubRepo: String get() = BuildConfig.BRAND_GITHUB_REPO

    /** Ссылка на страницу поддержки/доната (открывается в браузере из экрана помощи). */
    val donateUrl: String get() = BuildConfig.BRAND_DONATE_URL

    /** Страница с changelog и кнопкой скачивания APK (открывается при нажатии «Скачать» в диалоге обновления). */
    val updatePageUrl: String get() = BuildConfig.BRAND_UPDATE_PAGE_URL

    val pushCompatibleDomains: String get() = BuildConfig.PUSH_COMPATIBLE_DOMAINS
    val fcmAvailable: Boolean get() = BuildConfig.FCM_AVAILABLE
}
