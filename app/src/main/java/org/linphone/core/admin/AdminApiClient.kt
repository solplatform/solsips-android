package org.linphone.core.admin

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject
import org.linphone.core.tools.Log

/**
 * Client for xmobile-admin.
 *
 * URL admin API всегда по умолчанию `https://{domain}:8092` (для любого домена).
 * Для наших каталоговых доменов TCP идёт на catalog primary IP (SNI/Host = domain).
 * Обычные/публичные домены (sip.xdexboard.com и т.п.) в domain_records не добавляются
 * и через каталог для админки не запрашиваются.
 */
object AdminApiClient {
    private const val TAG = "[Admin API]"
    private const val TIMEOUT_MS = 15_000

    /** HTTPS base from catalog + IP to dial (WAN primary, else LAN). */
    data class Endpoint(
        val baseUrl: String,
        val connectHost: String = ""
    ) {
        fun trimBase(): String = baseUrl.trim().trimEnd('/')
    }

    data class Me(
        val id: Long,
        val identity: String,
        val login: String,
        val domain: String,
        val role: String,
        val canCreateAdmins: Boolean,
        val canGrantAdminCreate: Boolean,
        val subscriberQuota: Int?,
        val subscriberCount: Int = 0,
        val allocatedSubscriberQuota: Int = 0
    )

    data class BranchAccount(
        val id: Long,
        val identity: String,
        val login: String,
        val domain: String,
        val role: String,
        val ownerId: Long?,
        val canCreateAdmins: Boolean,
        val canGrantAdminCreate: Boolean,
        val activated: Boolean,
        val childCount: Int = 0,
        val subscriberQuota: Int? = null,
        val subscriberCount: Int = 0,
        val allocatedSubscriberQuota: Int = 0,
        val comment: String = ""
    )

    data class ChildrenPage(
        val parentId: Long,
        val parentSubscriberCount: Int,
        val parentAllocatedSubscriberQuota: Int,
        val accounts: List<BranchAccount>
    )

    /** Geolocation result from /v1/admin/geo endpoint */
    data class GeoResult(
        val country: String,
        val region: String,
        val city: String,
        val lat: Double? = null,
        val lng: Double? = null,
        val regionId: Int = 0,
        val cityId: Int = 0
    )

    /** Country entry for geo dropdown */
    data class GeoCountry(
        val id: Int,
        val code: String
    )

    /** Region entry for geo dropdown */
    data class GeoRegion(
        val id: Int,
        val name: String
    )

    /** City entry for geo dropdown */
    data class GeoCity(
        val id: Int,
        val name: String
    )

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()

        data class Err(
    val message: String,
    val httpCode: Int = 0,
    val code: String = "",
    val domain: String = "",
    val maxAccounts: Int? = null,
    val current: Int? = null,
    val projected: Int? = null
) : Result<Nothing>()
    }

    fun login(
        endpoint: Endpoint,
        domain: String,
        login: String,
        password: String
    ): Result<Pair<String, Me>> {
        val body = JSONObject()
            .put("domain", domain)
            .put("login", login)
            .put("password", password)
        return when (
            val r = request("POST", endpoint.trimBase() + "/v1/admin/login", endpoint = endpoint, body = body)
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val json = r.value
                val token = json.optString("token", "")
                val meObj = json.optJSONObject("me")
                if (token.isBlank() || meObj == null) {
                    Result.Err("login response missing token/me")
                } else {
                    Result.Ok(token to parseMe(meObj))
                }
            }
        }
    }

    /** Convenience when connectHost is already baked into a plain URL (tests / localhost). */
    fun login(baseUrl: String, domain: String, login: String, password: String): Result<Pair<String, Me>> =
        login(Endpoint(baseUrl), domain, login, password)

    fun me(endpoint: Endpoint, token: String): Result<Me> {
        return when (
            val r = request("GET", endpoint.trimBase() + "/v1/admin/me", endpoint = endpoint, token = token)
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val meObj = r.value.optJSONObject("me")
                    ?: return Result.Err("me missing")
                Result.Ok(parseMe(meObj))
            }
        }
    }

    fun listChildren(endpoint: Endpoint, token: String, parentId: Long): Result<ChildrenPage> {
        val url = endpoint.trimBase() + "/v1/admin/children?parent_id=$parentId"
        return when (val r = request("GET", url, endpoint = endpoint, token = token)) {
            is Result.Err -> r
            is Result.Ok -> {
                val arr = r.value.optJSONArray("accounts") ?: JSONArray()
                val list = ArrayList<BranchAccount>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    list.add(parseBranch(o))
                }
                Result.Ok(
                    ChildrenPage(
                        parentId = r.value.optLong("parent_id", parentId),
                        parentSubscriberCount = r.value.optInt("parent_subscriber_count", 0),
                        parentAllocatedSubscriberQuota = r.value.optInt(
                            "parent_allocated_subscriber_quota",
                            0
                        ),
                        accounts = list
                    )
                )
            }
        }
    }

    fun createSubscriber(
        endpoint: Endpoint,
        token: String,
        login: String,
        password: String,
        domain: String? = null,
        ownerId: Long? = null,
        comment: String? = null
    ): Result<BranchAccount> {
        val body = JSONObject().put("login", login).put("password", password)
        if (!domain.isNullOrBlank()) body.put("domain", domain)
        if (ownerId != null && ownerId > 0) body.put("owner_id", ownerId)
        if (!comment.isNullOrBlank()) body.put("comment", comment)
        return when (
            val r = request(
                "POST",
                endpoint.trimBase() + "/v1/admin/subscribers",
                endpoint = endpoint,
                token = token,
                body = body
            )
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val acc = r.value.optJSONObject("account")
                    ?: return Result.Err("account missing")
                Result.Ok(parseBranch(acc))
            }
        }
    }

    fun createAdmin(
        endpoint: Endpoint,
        token: String,
        login: String,
        password: String,
        canCreateAdmins: Boolean,
        canGrantAdminCreate: Boolean,
        subscriberQuota: Int? = null,
        ownerId: Long? = null,
        comment: String? = null
    ): Result<BranchAccount> {
        val body = JSONObject()
            .put("login", login)
            .put("password", password)
            .put("can_create_admins", canCreateAdmins)
            .put("can_grant_admin_create", canGrantAdminCreate)
        if (subscriberQuota != null) body.put("subscriber_quota", subscriberQuota)
        if (ownerId != null && ownerId > 0) body.put("owner_id", ownerId)
        if (!comment.isNullOrBlank()) body.put("comment", comment)
        return when (
            val r = request(
                "POST",
                endpoint.trimBase() + "/v1/admin/admins",
                endpoint = endpoint,
                token = token,
                body = body
            )
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val acc = r.value.optJSONObject("account")
                    ?: return Result.Err("account missing")
                Result.Ok(parseBranch(acc))
            }
        }
    }

    fun deleteSubscriber(endpoint: Endpoint, token: String, id: Long): Result<Unit> {
        return when (
            val r = request(
                "DELETE",
                endpoint.trimBase() + "/v1/admin/subscribers/$id",
                endpoint = endpoint,
                token = token
            )
        ) {
            is Result.Err -> r
            is Result.Ok -> Result.Ok(Unit)
        }
    }

    fun deleteAdmin(endpoint: Endpoint, token: String, id: Long): Result<Unit> {
        return when (
            val r = request(
                "DELETE",
                endpoint.trimBase() + "/v1/admin/admins/$id",
                endpoint = endpoint,
                token = token
            )
        ) {
            is Result.Err -> r
            is Result.Ok -> Result.Ok(Unit)
        }
    }

    /**
     * Самообслуживание: смена пароля своего SIP-аккаунта (та же запись `accounts`, которую
     * правит админ из раздела «Админ»). Токен админки не нужен — владение доказывается
     * текущим паролем, поэтому метод работает и для абонентов.
     */
    fun changeOwnPassword(
        endpoint: Endpoint,
        domain: String,
        login: String,
        currentPassword: String,
        newPassword: String
    ): Result<Unit> {
        val body = JSONObject()
            .put("domain", domain)
            .put("login", login)
            .put("current_password", currentPassword)
            .put("new_password", newPassword)
        return when (
            val r = request(
                "POST",
                endpoint.trimBase() + "/v1/account/password",
                endpoint = endpoint,
                body = body
            )
        ) {
            is Result.Err -> r
            is Result.Ok -> Result.Ok(Unit)
        }
    }

    fun patchSubscriber(
        endpoint: Endpoint,
        token: String,
        id: Long,
        activated: Boolean? = null,
        password: String? = null,
        comment: String? = null
    ): Result<BranchAccount> {
        val body = JSONObject()
        if (activated != null) body.put("activated", activated)
        if (!password.isNullOrEmpty()) body.put("password", password)
        if (comment != null) body.put("comment", comment)
        return when (
            val r = request(
                "PATCH",
                endpoint.trimBase() + "/v1/admin/subscribers/$id",
                endpoint = endpoint,
                token = token,
                body = body
            )
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val acc = r.value.optJSONObject("account")
                    ?: return Result.Err("account missing")
                Result.Ok(parseBranch(acc))
            }
        }
    }

    fun patchAdmin(
        endpoint: Endpoint,
        token: String,
        id: Long,
        activated: Boolean? = null,
        password: String? = null,
        canCreateAdmins: Boolean? = null,
        canGrantAdminCreate: Boolean? = null,
        subscriberQuota: Int? = null,
        clearQuota: Boolean = false,
        comment: String? = null
    ): Result<BranchAccount> {
        val body = JSONObject()
        if (activated != null) body.put("activated", activated)
        if (!password.isNullOrEmpty()) body.put("password", password)
        if (canCreateAdmins != null) body.put("can_create_admins", canCreateAdmins)
        if (canGrantAdminCreate != null) body.put("can_grant_admin_create", canGrantAdminCreate)
        if (comment != null) body.put("comment", comment)
        if (clearQuota) {
            body.put("clear_quota", true)
        } else if (subscriberQuota != null) {
            body.put("subscriber_quota", subscriberQuota)
        }
        return when (
            val r = request(
                "PATCH",
                endpoint.trimBase() + "/v1/admin/admins/$id",
                endpoint = endpoint,
                token = token,
                body = body
            )
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val acc = r.value.optJSONObject("account")
                    ?: return Result.Err("account missing")
                Result.Ok(parseBranch(acc))
            }
        }
    }

    /**
     * Получить IP-адрес клиента из запроса.
     * GET /v1/admin/myip → {"ip":"195.46.191.38"}
     */
    fun getMyIp(endpoint: Endpoint): Result<String> {
        return when (
            val r = request("GET", endpoint.trimBase() + "/v1/admin/myip", endpoint = endpoint)
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val ip = r.value.optString("ip", "").trim()
                if (ip.isNotEmpty()) {
                    Result.Ok(ip)
                } else {
                    Result.Err("myip response missing ip field")
                }
            }
        }
    }

    /**
     * Получить геолокацию по IP-адресу.
     * GET /v1/admin/geo?ip=195.46.191.38 → {"country":"RU","region":"Samara Oblast","city":"Tolyatti","region_id":499068,"city_id":482283}
     */
    fun getGeo(endpoint: Endpoint, ip: String): Result<GeoResult> {
        val url = endpoint.trimBase() + "/v1/admin/geo?ip=${java.net.URLEncoder.encode(ip, "UTF-8")}"
        return when (
            val r = request("GET", url, endpoint = endpoint)
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val country = r.value.optString("country", "")
                val region = r.value.optString("region", "")
                val city = r.value.optString("city", "")
                val lat = if (r.value.has("lat") && !r.value.isNull("lat")) r.value.optDouble("lat") else null
                val lng = if (r.value.has("lng") && !r.value.isNull("lng")) r.value.optDouble("lng") else null
                val regionId = r.value.optInt("region_id", 0)
                val cityId = r.value.optInt("city_id", 0)
                Result.Ok(GeoResult(country, region, city, lat, lng, regionId, cityId))
            }
        }
    }

    /**
     * Получить список стран для dropdown.
     * GET /v1/admin/geo/countries → {"countries":[{"country_id":160,"country":"RU"},...]}
     */
    fun getCountries(endpoint: Endpoint): Result<List<GeoCountry>> {
        return when (
            val r = request("GET", endpoint.trimBase() + "/v1/admin/geo/countries", endpoint = endpoint)
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val arr = r.value.optJSONArray("countries") ?: JSONArray()
                val list = ArrayList<GeoCountry>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i)
                    if (obj == null) continue
                    list.add(
                        GeoCountry(
                        id = obj.optInt("country_id"),
                        code = obj.optString("country", "").trim()
                    )
                    )
                }
                Result.Ok(list)
            }
        }
    }

    /**
     * Получить список регионов для указанной страны.
     * GET /v1/admin/geo/regions?country_id=185 → {"regions":[{"region_id":499068,"region":"Samara Oblast"},...]}
     */
    fun getRegions(endpoint: Endpoint, countryId: Int): Result<List<GeoRegion>> {
        val url = endpoint.trimBase() + "/v1/admin/geo/regions?country_id=$countryId"
        return when (
            val r = request("GET", url, endpoint = endpoint)
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val arr = r.value.optJSONArray("regions") ?: JSONArray()
                val list = ArrayList<GeoRegion>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i)
                    if (obj == null) continue
                    list.add(
                        GeoRegion(
                        id = obj.optInt("region_id"),
                        name = obj.optString("region", "").trim()
                    )
                    )
                }
                Result.Ok(list)
            }
        }
    }

    /**
     * Получить список городов для указанного региона.
     * GET /v1/admin/geo/cities?region_id=499068 → {"cities":[{"city_id":482283,"city":"Tolyatti"},...]}
     */
    fun getCities(endpoint: Endpoint, regionId: Int): Result<List<GeoCity>> {
        val url = endpoint.trimBase() + "/v1/admin/geo/cities?region_id=$regionId"
        return when (
            val r = request("GET", url, endpoint = endpoint)
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                val arr = r.value.optJSONArray("cities") ?: JSONArray()
                val list = ArrayList<GeoCity>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i)
                    if (obj == null) continue
                    list.add(
                        GeoCity(
                        id = obj.optInt("city_id"),
                        name = obj.optString("city", "").trim()
                    )
                    )
                }
                Result.Ok(list)
            }
        }
    }

    /**
     * Отправить промо-запрос для накопления статистики.
     * GET /v1/admin/promo/request?country_code={ISO}&region_code={ID}&region_name={NAME}&city_id={ID}&city_name={NAME}&postal_code={ZIP}&domain={DOMAIN}
     *
     * domain — SIP-домен аккаунта (например solsip.com).
     * DNS-верификация на сервере убрана: TCP-диал уже аутентифицирует запрос.
     */
    fun sendPromoRequest(
        endpoint: Endpoint,
        countryCode: String,
        regionCode: Int,
        regionName: String,
        cityId: Int,
        cityName: String,
        postalCode: String?,
        domain: String
    ): Result<Unit> {
        val params = buildString {
            append("country_code=$countryCode")
            append("&region_code=$regionCode")
            if (!regionName.isNullOrBlank()) append("&region_name=${java.net.URLEncoder.encode(regionName, "UTF-8")}")
            append("&city_id=$cityId")
            if (!cityName.isNullOrBlank()) append("&city_name=${java.net.URLEncoder.encode(cityName, "UTF-8")}")
            if (!domain.isBlank()) append("&domain=${java.net.URLEncoder.encode(domain, "UTF-8")}")
            if (!postalCode.isNullOrBlank()) append("&postal_code=${java.net.URLEncoder.encode(postalCode, "UTF-8")}")
        }
        val url = endpoint.trimBase() + "/v1/admin/promo/request?$params"
        return when (
            val r = request("GET", url, endpoint = endpoint)
        ) {
            is Result.Err -> r
            is Result.Ok -> Result.Ok(Unit)
        }
    }

    /**
     * Отправить клик по промо-баннеру.
     * GET /v1/admin/promo/click?country_code={ISO}&region_code={ID}&city_id={ID}&domain={DOMAIN}
     */
    fun sendPromoClick(
        endpoint: Endpoint,
        countryCode: String,
        regionCode: Int,
        regionName: String,
        cityId: Int,
        cityName: String,
        domain: String
    ): Result<Unit> {
        val params = buildString {
            append("country_code=$countryCode")
            append("&region_code=$regionCode")
            if (!regionName.isNullOrBlank()) append("&region_name=${java.net.URLEncoder.encode(regionName, "UTF-8")}")
            append("&city_id=$cityId")
            if (!cityName.isNullOrBlank()) append("&city_name=${java.net.URLEncoder.encode(cityName, "UTF-8")}")
            if (!domain.isBlank()) append("&domain=${java.net.URLEncoder.encode(domain, "UTF-8")}")
        }
        val url = endpoint.trimBase() + "/v1/admin/promo/click?$params"
        return when (
            val r = request("GET", url, endpoint = endpoint)
        ) {
            is Result.Err -> r
            is Result.Ok -> Result.Ok(Unit)
        }
    }

    /**
     * Получить недельную статистику промо-запросов напрямую с xmobile-dns.
     * GET https://dns.xdexboard.com/v1/admin/promo-stats?country_code={ISO}&region_code={ID}&city_id={ID}&postal_code={ZIP}&postal_code={ZIP2}...
     *
     * Возвращает данные за последние 7 дней, агрегированные по дням.
     * Фильтрация по параметрам (все необязательные).
     * postalCodes — может быть несколько (разные индексы суммируются).
     */
    fun getWeeklyPromoStats(
        dnsUrl: String = "https://dns.xdexboard.com",
        countryCode: String? = null,
        regionCode: Int? = null,
        cityId: Int? = null,
        postalCodes: List<String>? = null
    ): Result<List<PromoStatsRow>> {
        val params = mutableListOf<String>()
        if (!countryCode.isNullOrBlank()) params.add("country_code=${java.net.URLEncoder.encode(countryCode, "UTF-8")}")
        if (regionCode != null && regionCode > 0) params.add("region_code=$regionCode")
        if (cityId != null && cityId > 0) params.add("city_id=$cityId")
        if (!postalCodes.isNullOrEmpty()) {
            for (pc in postalCodes) {
                params.add("postal_code=${java.net.URLEncoder.encode(pc, "UTF-8")}")
            }
        }

        val url = if (params.isNotEmpty()) {
            dnsUrl + "/v1/admin/promo-stats?" + params.joinToString("&")
        } else {
            dnsUrl + "/v1/admin/promo-stats"
        }

        android.util.Log.i("[AdminApiClient]", "getWeeklyPromoStats: URL=$url")

        return when (
            val r = request("GET", url)
        ) {
            is Result.Err -> r
            is Result.Ok -> {
                android.util.Log.i("[AdminApiClient]", "getWeeklyPromoStats: raw response=${r.value}")
                val arr = r.value.optJSONArray("rows")
                android.util.Log.i("[AdminApiClient]", "getWeeklyPromoStats: rows array=${arr?.length() ?: 0}")
                val list = ArrayList<PromoStatsRow>(arr?.length() ?: 0)
                arr?.let {
                    for (i in 0 until it.length()) {
                        val rowObj = it.optJSONObject(i)
                        if (rowObj == null) continue
                        list.add(
                            PromoStatsRow(
                                statDate = rowObj.optString("stat_date", ""),
                                domain = rowObj.optString("domain", ""),
                                countryCode = rowObj.optString("country_code", ""),
                                regionCode = rowObj.optInt("region_code", 0),
                                cityId = rowObj.optInt("city_id", 0),
                                postalCode = rowObj.optString("postal_code", ""),
                                requestCount = rowObj.optInt("total_count", rowObj.optInt("request_count", 0))
                            )
                        )
                    }
                }
                Result.Ok(list)
            }
        }
    }

    /** Строка статистики промо-запросов */
    data class PromoStatsRow(
        val statDate: String,
        val domain: String,
        val countryCode: String,
        val regionCode: Int,
        val cityId: Int,
        val postalCode: String,
        val requestCount: Int
    )

    private fun parseMe(o: JSONObject): Me {
        val quota = if (o.isNull("subscriber_quota")) null else o.optInt("subscriber_quota")
        return Me(
            id = o.optLong("id"),
            identity = o.optString("identity"),
            login = o.optString("login"),
            domain = o.optString("domain"),
            role = o.optString("role"),
            canCreateAdmins = o.optBoolean("can_create_admins"),
            canGrantAdminCreate = o.optBoolean("can_grant_admin_create"),
            subscriberQuota = quota,
            subscriberCount = o.optInt("subscriber_count", 0),
            allocatedSubscriberQuota = o.optInt("allocated_subscriber_quota", 0)
        )
    }

    private fun parseBranch(o: JSONObject): BranchAccount {
        val owner = if (o.isNull("owner_id")) null else o.optLong("owner_id")
        val quota = if (o.isNull("subscriber_quota")) null else o.optInt("subscriber_quota")
        return BranchAccount(
            id = o.optLong("id"),
            identity = o.optString("identity"),
            login = o.optString("login"),
            domain = o.optString("domain"),
            role = o.optString("role"),
            ownerId = owner,
            canCreateAdmins = o.optBoolean("can_create_admins"),
            canGrantAdminCreate = o.optBoolean("can_grant_admin_create"),
            activated = o.optBoolean("activated", true),
            childCount = o.optInt("child_count", 0),
            subscriberQuota = quota,
            subscriberCount = o.optInt("subscriber_count", 0),
            allocatedSubscriberQuota = o.optInt("allocated_subscriber_quota", 0),
            comment = o.optString("comment", "")
        )
    }

    private fun request(
        method: String,
        url: String,
        endpoint: Endpoint,
        token: String? = null,
        body: JSONObject? = null
    ): Result<JSONObject> {
        var conn: HttpURLConnection? = null
        return try {
            val logical = URL(url)
            val tlsName = logical.host
            val dialHost = endpoint.connectHost.trim().ifBlank { logical.host }
            val dialUrl = if (dialHost.equals(logical.host, ignoreCase = true)) {
                logical
            } else {
                URL(logical.protocol, dialHost, logical.port, logical.file)
            }
            conn = (dialUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                // Preserve virtual host for reverse proxies / Go http.Server.
                if (!dialHost.equals(logical.host, ignoreCase = true)) {
                    val port = logical.port
                    val hostHeader = if (port > 0 && port != logical.defaultPort) {
                        "${logical.host}:$port"
                    } else {
                        logical.host
                    }
                    setRequestProperty("Host", hostHeader)
                }
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                if (this is HttpsURLConnection) {
                    sslSocketFactory = CatalogHttps.socketFactoryForServerName(tlsName)
                    hostnameVerifier = CatalogHttps.hostnameVerifier(tlsName)
                }
                try {
                    requestMethod = method
                } catch (_: ProtocolException) {
                    try {
                        val f = HttpURLConnection::class.java.getDeclaredField("method")
                        f.isAccessible = true
                        f.set(this, method)
                    } catch (e: Exception) {
                        throw ProtocolException("Cannot set HTTP method $method: ${e.message}")
                    }
                }
            }
            if (body != null) {
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(body.toString()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
            if (code !in 200..299) {
                val parsed = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    null
                }
                val err = parsed?.optString("error", text) ?: text
                val errCode = parsed?.optString("code", "")?.ifBlank { err } ?: err
                val domain = parsed?.optString("domain", "") ?: ""
                val maxAcc = parsed?.takeIf { !it.isNull("max_accounts") }?.optInt("max_accounts")
                val cur = parsed?.takeIf { !it.isNull("current") }?.optInt("current")
                val proj = parsed?.takeIf { !it.isNull("projected") }?.optInt("projected")
                Log.e("$TAG $method $url (dial=$dialHost) → $code $err")
                return Result.Err(
                    err.ifBlank { "HTTP $code" },
                    code,
                    errCode,
                    domain = domain,
                    maxAccounts = maxAcc,
                    current = cur,
                    projected = proj
                )
            }
            if (text.isBlank()) Result.Ok(JSONObject()) else Result.Ok(JSONObject(text))
        } catch (e: Exception) {
            Log.e("$TAG $method $url failed: $e")
            Result.Err(e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /** Request without catalog endpoint (for direct xmobile-dns calls) */
    private fun request(
        method: String,
        url: String
    ): Result<JSONObject> {
        var conn: HttpURLConnection? = null
        return try {
            val logical = URL(url)
            val tlsName = logical.host
            conn = (logical.openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                if (this is HttpsURLConnection) {
                    sslSocketFactory = CatalogHttps.socketFactoryForServerName(tlsName)
                    hostnameVerifier = CatalogHttps.hostnameVerifier(tlsName)
                }
                requestMethod = method
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
            if (code !in 200..299) {
                val parsed = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    null
                }
                val err = parsed?.optString("error", text) ?: text
                Log.e("$TAG $method $url → $code $err")
                return Result.Err(err.ifBlank { "HTTP $code" }, code)
            }
            if (text.isBlank()) Result.Ok(JSONObject()) else Result.Ok(JSONObject(text))
        } catch (e: Exception) {
            Log.e("$TAG $method $url failed: $e")
            Result.Err(e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }
}
