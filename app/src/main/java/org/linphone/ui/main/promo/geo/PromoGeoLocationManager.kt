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
package org.linphone.ui.main.promo.geo

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.linphone.core.admin.AdminApiClient
import org.linphone.core.admin.AdminEndpointResolver
import org.linphone.core.dns.DomainCatalogController
import org.linphone.ui.main.promo.PromoJsonLoader
import java.net.HttpURLConnection
import java.net.URL
import org.linphone.core.tools.Log

/**
 * Модель геолокации.
 *
 * Содержит информацию о стране, регионе, городе и дополнительных данных,
 * полученных от сервера xmobile-admin (Sypex Geo).
 */
data class GeoLocation(
    val country: String,
    val region: String,
    val city: String,
    val regionId: Int = 0,
    val cityId: Int = 0,
    val lat: Double? = null,
    val lng: Double? = null
) {
    /**
     * Полное местоположение в формате "City, Region, Country" или "District, City, Region, Country".
     */
    val fullLocation: String
        get() = buildString {
            if (city.isNotEmpty()) append(city)
            if (region.isNotEmpty()) {
                if (isNotEmpty()) append(", ")
                append(region)
            }
            if (country.isNotEmpty()) {
                if (isNotEmpty()) append(", ")
                append(country)
            }
            if (isEmpty()) append("-")
        }
}

/**
 * Данные для dropdown геолокации.
 *
 * Содержит полные списки стран, регионов и городов для построения каскадных spinner'ов.
 */
data class GeoDropdownData(
    val countries: List<AdminApiClient.GeoCountry>,
    val regions: List<AdminApiClient.GeoRegion> = emptyList(),
    val cities: List<AdminApiClient.GeoCity> = emptyList()
)

/**
 * Менеджер геолокации для promo-окна.
 *
 * Определяет геолокацию через сервер xmobile-admin (Sypex Geo).
 * Клиент не запрашивает разрешения на геолокацию.
 *
 * Архитектура:
 * 1. resolveGeo() → getExternalIp() → getGeo() — полный пайплайн определения геолокации
 * 2. loadCountries() → loadRegions() → loadCities() — каскадная загрузка dropdown
 */
class PromoGeoLocationManager(
    private val context: Context,
    private val endpoint: AdminApiClient.Endpoint
) {
    companion object {
        private const val TAG = "[Promo Geo]"

        // API seeip.org — fallback для определения внешнего IP
        // Используется только если сервер вернул локальный IP
        private const val SEEIP_URL = "https://api.seeip.org/jsonip"
        private const val CONNECT_TIMEOUT_MS = 5000
        private const val READ_TIMEOUT_MS = 10000

        // Маски внутренних IP (RFC 1918 + loopback)
        private val PRIVATE_IP_PATTERNS = listOf(
            Regex("^10\\."),
            Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\."),
            Regex("^192\\.168\\."),
            Regex("^127\\."),
            Regex("^0\\.")
        )

        // ============================================================
        // Promo tracking: загрузка JSON + отправка статистики при старте
        // ============================================================

        private var trackingJob: Job? = null

        /**
         * Полный пайплайн трекинга: resolveGeo → loadPromoJson → sendPromoRequest.
         * Вызывать при старте приложения.
         */
        fun startPromoTracking(context: android.content.Context, coreContext: org.linphone.core.CoreContext) {
            // Отменяем предыдущий трекинг — каждый запуск приложения = новый трекинг
            trackingJob?.cancel()
            trackingJob = null

            android.util.Log.i("PromoTracker", ">>> startPromoTracking: ENTRY <<<")
            Log.i(TAG, ">>> startPromoTracking: ENTRY <<<")
            android.util.Log.i("PromoTracker", "startPromoTracking: launching coroutine...")
            trackingJob = CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                Log.i(TAG, "startPromoTracking: coroutine started")
                try {
                    // 1. Определить endpoint из домена аккаунта
                    val domain = coreContext.core.defaultAccount?.params?.identityAddress?.domain ?: "sip.xdexboard.com"
                    Log.d(TAG, "startPromoTracking: domain=$domain")
                    val catalogEntry = DomainCatalogController.loadEntry(domain)
                    val endpoint = AdminEndpointResolver.forAccount(domain, catalogEntry)
                    val geoContext = context.applicationContext

                    // 2. Создать менеджер геолокации
                    val geoManager = PromoGeoLocationManager(geoContext, endpoint)

                    // 3. Определить геолокацию
                    val geo = geoManager.resolveGeo()
                    if (geo == null) {
                        android.util.Log.w("PromoTracker", "startPromoTracking: geo resolution failed")
                        Log.w(TAG, "startPromoTracking: geo resolution failed, skipping")
                        return@launch
                    }
                    android.util.Log.i("PromoTracker", "startPromoTracking: geo resolved: ${geo.fullLocation} country=${geo.country} regionId=${geo.regionId} cityId=${geo.cityId}")

                    // 4. Параллельно: loadPromoJson + sendPromoRequest
                    android.util.Log.i("PromoTracker", "startPromoTracking: calling loadPromoJson country=${geo.country} regionId=${geo.regionId} cityId=${geo.cityId}")
                    launch {
                        try {
                            // regionCode = numeric ID (499), cityId = numeric ID (1234)
                            android.util.Log.i("PromoTracker", "loadPromoJson: starting for ${geo.country}/${geo.regionId}/${geo.cityId}")
                            PromoJsonLoader.loadPromoJson(geo.country, geo.regionId, geo.cityId.toString(), null)
                        } catch (e: Exception) {
                            android.util.Log.e("PromoTracker", "Promo JSON load failed: ${e.message}", e)
                            Log.w(TAG, "Promo JSON load failed: ${e.message}", e)
                        }
                    }

                    launch {
                        try {
                            AdminApiClient.sendPromoRequest(
                                endpoint,
                                geo.country,
                                geo.regionId,
                                geo.region,
                                geo.cityId,
                                geo.city,
                                null, // postalCode
                                domain // SIP-домен аккаунта
                            )
                        } catch (e: Exception) {
                            Log.w(TAG, "Promo request send failed: ${e.message}", e)
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "startPromoTracking failed: ${e.message}", e)
                }
            }
        }
    }

    // ============================================================
    // Публичный API
    // ============================================================

    /**
     * Определить геолокацию текущего IP.
     *
     * Полный пайплайн:
     * 1. getExternalIp() — получает внешний IP (с fallback на seeip.org)
     * 2. getGeo() — получает геолокацию через xmobile-admin
     *
     * @return GeoLocation или null при ошибке
     */
    suspend fun resolveGeo(): GeoLocation? = withContext(Dispatchers.IO) {
        Log.i(TAG, "resolveGeo: START")

        val ip = getExternalIp()
        Log.i(TAG, "resolveGeo: external IP=$ip")

        if (ip != null) {
            Log.d(TAG, "Calling getGeo for IP: $ip")
            val geo = getGeo(ip)
            Log.d(TAG, "getGeo result: ${geo?.fullLocation ?: "null"}")
            geo
        } else {
            Log.w(TAG, "Failed to resolve external IP")
            null
        }
    }

    /**
     * Получить внешний IP-адрес устройства.
     *
     * Приоритет:
     * 1. xmobile-admin (GET /v1/admin/myip) — работает если клиент и сервер в разных сетях
     * 2. seeip.org — fallback если сервер вернул локальный IP (клиент и сервер в одной сети)
     *
     * @return IP-адрес в формате "x.x.x.x" или null при ошибке
     */
    private suspend fun getExternalIp(): String? = withContext(Dispatchers.IO) {
        // 1. Пробуем получить IP через сервер
        val serverIp = try {
            Log.d(TAG, "Getting external IP from xmobile-admin")
            val result = AdminApiClient.getMyIp(endpoint)
            if (result is AdminApiClient.Result.Ok) {
                val ip = result.value
                Log.d(TAG, "Server returned IP: $ip")
                ip
            } else {
                val err = result as AdminApiClient.Result.Err
                Log.w(TAG, "Server IP request failed: ${err.message}")
                ""
            }
        } catch (e: Exception) {
            Log.w(TAG, "Server IP request exception: ${e.message}")
            ""
        }

        // 2. Если сервер вернул локальный IP — используем seeip.org
        if (serverIp.isNotEmpty() && isPrivateIp(serverIp)) {
            Log.w(TAG, "Server returned private IP $serverIp, falling back to seeip.org")
            val seeipIp = getIpFromSeeip()
            Log.i(TAG, "getExternalIp: seeip.org returned $seeipIp")
            return@withContext seeipIp
        }

        // 3. Возвращаем IP с сервера (или null)
        if (serverIp.isNotEmpty()) {
            Log.i(TAG, "getExternalIp: returning server IP $serverIp")
            serverIp
        } else {
            // Сервер недоступен — пробуем seeip.org напрямую
            Log.w(TAG, "Server unavailable, trying seeip.org directly")
            getIpFromSeeip()
        }
    }

    /**
     * Получить внешний IP через seeip.org.
     */
    private fun getIpFromSeeip(): String? {
        try {
            Log.d(TAG, "Getting external IP from seeip.org")
            val conn = (URL(SEEIP_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val text = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(text)
                val ip = json.optString("ip", "").trim()
                if (ip.isNotEmpty()) {
                    Log.d(TAG, "External IP from seeip.org: $ip")
                    conn.disconnect()
                    return ip
                }
            }
            conn.disconnect()
            Log.w(TAG, "seeip.org returned non-200 or empty IP: $code")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get external IP from seeip.org: ${e.message}", e)
        }
        return null
    }

    /**
     * Получить геолокацию по IP-адресу через xmobile-admin (Sypex Geo).
     *
     * @param ip IP-адрес для геолокации
     * @return GeoLocation или null при ошибке
     */
    private suspend fun getGeo(ip: String): GeoLocation? = withContext(Dispatchers.IO) {
        Log.i(TAG, "getGeo: calling AdminApiClient for IP=$ip")

        val result = try {
            AdminApiClient.getGeo(endpoint, ip)
        } catch (e: Exception) {
            Log.e(TAG, "getGeo failed for IP $ip: ${e.message}", e)
            AdminApiClient.Result.Err("request failed")
        }

        when (result) {
            is AdminApiClient.Result.Ok -> {
                val geoResult = result.value
                val country = geoResult.country.trim()
                val region = geoResult.region.trim()
                val city = geoResult.city.trim()

                if (country.isNotEmpty() || region.isNotEmpty() || city.isNotEmpty()) {
                    Log.i(TAG, "getGeo resolved: country=$country region=$region city=$city regionId=${geoResult.regionId} cityId=${geoResult.cityId}")
                    
                    saveGeoForClickTracking(country, geoResult.regionId, region, geoResult.cityId, city)
                    
                    GeoLocation(
                        country = country,
                        region = region,
                        city = city,
                        regionId = geoResult.regionId,
                        cityId = geoResult.cityId,
                        lat = geoResult.lat,
                        lng = geoResult.lng
                    )
                } else {
                    Log.w(TAG, "getGeo empty data for IP: $ip")
                    null
                }
            }
            is AdminApiClient.Result.Err -> {
                Log.w(TAG, "getGeo failed for IP $ip: ${result.message}")
                null
            }
        }
    }

    /**
     * Проверить, является ли IP внутренним (локальным).
     */
    private fun isPrivateIp(ip: String): Boolean {
        return PRIVATE_IP_PATTERNS.any { it.containsMatchIn(ip) }
    }

    // ============================================================
    // Dropdown API
    // ============================================================

    /**
     * Получить список всех стран для dropdown.
     *
     * @return Список GeoCountry (id + code) или null при ошибке
     */
    suspend fun loadCountries(): List<AdminApiClient.GeoCountry>? = withContext(Dispatchers.IO) {
        Log.d(TAG, "Loading countries list")
        val result = try {
            AdminApiClient.getCountries(endpoint)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load countries: ${e.message}", e)
            AdminApiClient.Result.Err("request failed")
        }

        when (result) {
            is AdminApiClient.Result.Ok -> {
                val countries = result.value
                Log.d(TAG, "Loaded ${countries.size} countries")
                countries
            }
            is AdminApiClient.Result.Err -> {
                Log.w(TAG, "Failed to load countries: ${result.message}")
                null
            }
        }
    }

    /**
     * Получить список регионов для указанной страны (по country_id).
     *
     * @param countryId ID страны
     * @return Список GeoRegion (id + name) или null при ошибке
     */
    suspend fun loadRegions(countryId: Int): List<AdminApiClient.GeoRegion>? = withContext(Dispatchers.IO) {
        Log.d(TAG, "Loading regions for country_id: $countryId")
        val result = try {
            AdminApiClient.getRegions(endpoint, countryId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load regions for $countryId: ${e.message}", e)
            AdminApiClient.Result.Err("request failed")
        }

        when (result) {
            is AdminApiClient.Result.Ok -> {
                val regions = result.value
                Log.d(TAG, "Loaded ${regions.size} regions for country_id=$countryId")
                regions
            }
            is AdminApiClient.Result.Err -> {
                Log.w(TAG, "Failed to load regions for $countryId: ${result.message}")
                null
            }
        }
    }

    /**
     * Получить список городов для указанного региона (по region_id).
     *
     * @param regionId ID региона
     * @return Список GeoCity (id + name) или null при ошибке
     */
    suspend fun loadCities(regionId: Int): List<AdminApiClient.GeoCity>? = withContext(Dispatchers.IO) {
        Log.d(TAG, "Loading cities for region_id: $regionId")
        val result = try {
            AdminApiClient.getCities(endpoint, regionId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load cities for $regionId: ${e.message}", e)
            AdminApiClient.Result.Err("request failed")
        }

        when (result) {
            is AdminApiClient.Result.Ok -> {
                val cities = result.value
                Log.d(TAG, "Loaded ${cities.size} cities for region_id=$regionId")
                cities
            }
            is AdminApiClient.Result.Err -> {
                Log.w(TAG, "Failed to load cities for $regionId: ${result.message}")
                null
            }
        }
    }

    /** Сохранить geo-данные для трекинга кликов */
    fun saveGeoForClickTracking(country: String, regionId: Int, region: String, cityId: Int, city: String) {
        val prefs = context.getSharedPreferences("promo_prefs", 0)
        prefs.edit()
            .putString("geo_country", country)
            .putInt("geo_region_id", regionId)
            .putString("geo_region", region)
            .putInt("geo_city_id", cityId)
            .putString("geo_city", city)
            .apply()
    }
}
