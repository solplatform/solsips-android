package org.linphone.ui.main.promo

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Загрузчик промо-JSON с каскадным разрешением.
 *
 * Приоритет (deepest match wins):
 * 1. promo/{CC}/{REG}/{City}/{PostalCode}.json
 * 2. promo/{CC}/{REG}/{City}.json
 * 3. promo/{CC}/{REG}.json
 * 4. promo/{CC}.json
 * 5. promo/WORLD.json
 *
 * JSON всегда загружается с сервера — картинки кэширует Coil3.
 */
object PromoJsonLoader {
    private const val TAG = "[Promo JSON]"
    private const val BASE_URL = "https://solplatform.github.io/promo"
    
    // Автоподгружаемая реклама — отдельный префс от Promo-окна (ручные настройки)
    private const val AUTO_PROMO_PREFS = "auto_promo_prefs"
    private const val KEY_AUTO_LIGHT_PORTRAIT_URL = "auto_light_portrait_url"
    private const val KEY_AUTO_LIGHT_LANDSCAPE_URL = "auto_light_landscape_url"
    private const val KEY_AUTO_DARK_PORTRAIT_URL = "auto_dark_portrait_url"
    private const val KEY_AUTO_DARK_LANDSCAPE_URL = "auto_dark_landscape_url"
    private const val KEY_AUTO_LIGHT_ALPHA = "auto_light_alpha"
    private const val KEY_AUTO_LIGHT_COLOR = "auto_light_color"
    private const val KEY_AUTO_DARK_ALPHA = "auto_dark_alpha"
    private const val KEY_AUTO_DARK_COLOR = "auto_dark_color"
    private const val KEY_AUTO_EXTERNAL_URL = "auto_external_url"
    
    // Ключи ротации (перебор всех активных items)
    private const val KEY_ACTIVE_COUNT = "auto_active_count"
    private const val KEY_ROTATION_INDEX = "auto_rotation_index"
    private const val KEY_LAST_ROTATION_DATE = "auto_last_rotation_date"
    
    // Индексированные ключи для хранения всех активных items
    private const val KEY_ACTIVE_LIGHT_PORTRAIT_FMT = "auto_active_light_portrait_%d"
    private const val KEY_ACTIVE_LIGHT_LANDSCAPE_FMT = "auto_active_light_landscape_%d"
    private const val KEY_ACTIVE_DARK_PORTRAIT_FMT = "auto_active_dark_portrait_%d"
    private const val KEY_ACTIVE_DARK_LANDSCAPE_FMT = "auto_active_dark_landscape_%d"
    private const val KEY_ACTIVE_LIGHT_ALPHA_FMT = "auto_active_light_alpha_%d"
    private const val KEY_ACTIVE_LIGHT_COLOR_FMT = "auto_active_light_color_%d"
    private const val KEY_ACTIVE_DARK_ALPHA_FMT = "auto_active_dark_alpha_%d"
    private const val KEY_ACTIVE_DARK_COLOR_FMT = "auto_active_dark_color_%d"
    private const val KEY_ACTIVE_EXTERNAL_URL_FMT = "auto_active_external_url_%d"
    
    // SHA256 хеши изображений для проверки целостности
    private const val KEY_ACTIVE_LIGHT_PORTRAIT_SHA256_FMT = "auto_active_light_portrait_sha256_%d"
    private const val KEY_ACTIVE_LIGHT_LANDSCAPE_SHA256_FMT = "auto_active_light_landscape_sha256_%d"
    private const val KEY_ACTIVE_DARK_PORTRAIT_SHA256_FMT = "auto_active_dark_portrait_sha256_%d"
    private const val KEY_ACTIVE_DARK_LANDSCAPE_SHA256_FMT = "auto_active_dark_landscape_sha256_%d"

    data class PromoResult(
        val level: String,
        val countryCode: String,
        val regionCode: String,
        val cityId: String,
        val regionName: String?,
        val cityName: String?,
        val items: JSONArray,
        val selectedItemId: String? = null
    )

    /**
     * Загрузить промо-JSON с каскадным разрешением.
     *
     * @param countryCode ISO код страны (напр. "RU")
     * @param regionCode ID региона (напр. 499)
     * @param cityId ID города (напр. "1234")
     * @param postalCode Почтовый индекс (напр. "344900")
     * @return PromoResult или null при ошибке
     */
    suspend fun loadPromoJson(
        countryCode: String,
        regionCode: Int,
        cityId: String,
        postalCode: String?
    ): PromoResult? = withContext(Dispatchers.IO) {
        Log.d(TAG, "loadPromoJson: country=$countryCode region=$regionCode city=$cityId postal=$postalCode")

        // JSON всегда загружаем с сервера — картинки кэширует Coil3, но JSON критичен
        Log.d(TAG, "loadPromoJson: skipping cache, loading fresh JSON from server")

        // Каскадный поиск от deepest к shallowest
        val result = tryLoadCascade(
            countryCode = countryCode,
            regionCode = regionCode,
            cityId = cityId,
            postalCode = postalCode
        )

        if (result != null) {
            saveAutoPromoUrls(result)
            Log.d(TAG, "Loaded promo JSON: level=${result.level} selected_item=${result.selectedItemId} items_count=${result.items.length()}")
        } else {
            Log.w(TAG, "No promo JSON found for $countryCode")
        }

        result
    }

    /**
     * Сохранить URL картинок из ВСЕХ активных items в auto_promo_prefs с ротацией.
     * При каждом запуске приложения перебирает все актуальные items по очереди.
     */
    private fun saveAutoPromoUrls(result: PromoResult) {
        try {
            val context = org.linphone.LinphoneApplication.coreContext.context
            val prefs = context.getSharedPreferences(AUTO_PROMO_PREFS, 0)
            val items = result.items
            if (items.length() == 0) {
                Log.w(TAG, "saveAutoPromoUrls: no items in JSON")
                return
            }
            
            Log.d(TAG, "saveAutoPromoUrls: items_count=${items.length()} selectedItemId=${result.selectedItemId}")
            
            // 1. Фильтруем все активные items по placement_from/placement_to
            val activeItems = mutableListOf<JSONObject>()
            val now = System.currentTimeMillis()
            for (i in 0 until items.length()) {
                try {
                    val item = items.getJSONObject(i)
                    val placementFrom = item.optString("placement_from", "").trim()
                    val placementTo = item.optString("placement_to", "").trim()
                    val itemId = item.optString("id", "")
                    
                    val fromOk = placementFrom.isEmpty() || parseUtcTimestamp(placementFrom) <= now
                    val toOk = placementTo.isEmpty() || parseUtcTimestamp(placementTo) >= now
                    
                    if (fromOk && toOk) {
                        activeItems.add(item)
                        Log.d(TAG, "saveAutoPromoUrls: item[$i] id=$itemId is ACTIVE (from=$placementFrom, to=$placementTo)")
                    } else {
                        Log.d(TAG, "saveAutoPromoUrls: item[$i] id=$itemId is INACTIVE (fromOk=$fromOk, toOk=$toOk)")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "saveAutoPromoUrls: failed to parse item at index $i")
                }
            }
            
            if (activeItems.isEmpty()) {
                Log.w(TAG, "saveAutoPromoUrls: no active items found after filtering")
                return
            }
            
            Log.d(TAG, "saveAutoPromoUrls: found ${activeItems.size} active items")
            
            // 2. Сохраняем количество активных items
            val editor = prefs.edit()
            editor.putInt(KEY_ACTIVE_COUNT, activeItems.size)
            
            // 3. Сохраняем ВСЕ активные items с индексами
            for (idx in activeItems.indices) {
                val item = activeItems[idx]
                val themes = item.optJSONObject("themes")
                if (themes == null) {
                    Log.w(TAG, "saveAutoPromoUrls: item[$idx] id=${item.optString("id", "")} has no themes, skipping")
                    continue
                }
                
                val light = themes.optJSONObject("light")
                val dark = themes.optJSONObject("dark")
                
                if (light != null) {
                    val lp = light.optString("portrait_img", "")
                    val ll = light.optString("landscape_img", "")
                    val lpSha = light.optString("portrait_sha256", "")
                    val llSha = light.optString("landscape_sha256", "")
                    val lightAlpha = light.optDouble("alpha", 0.25)
                    val lightColor = light.optString("color", "#808080")
                    
                    if (lp.isNotEmpty()) editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_PORTRAIT_FMT, idx), lp)
                    if (ll.isNotEmpty()) editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_LANDSCAPE_FMT, idx), ll)
                    if (lpSha.isNotEmpty()) editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_PORTRAIT_SHA256_FMT, idx), lpSha)
                    if (llSha.isNotEmpty()) editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_LANDSCAPE_SHA256_FMT, idx), llSha)
                    editor.putFloat(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_ALPHA_FMT, idx), lightAlpha.toFloat())
                    editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_COLOR_FMT, idx), lightColor)
                    Log.d(TAG, "saveAutoPromoUrls: saved item[$idx] light portrait=$lp sha=$lpSha, alpha=$lightAlpha, color=$lightColor")
                }
                
                if (dark != null) {
                    val dp = dark.optString("portrait_img", "")
                    val dl = dark.optString("landscape_img", "")
                    val dpSha = dark.optString("portrait_sha256", "")
                    val dlSha = dark.optString("landscape_sha256", "")
                    val darkAlpha = dark.optDouble("alpha", 0.25)
                    val darkColor = dark.optString("color", "#808080")
                    
                    if (dp.isNotEmpty()) editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_PORTRAIT_FMT, idx), dp)
                    if (dl.isNotEmpty()) editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_LANDSCAPE_FMT, idx), dl)
                    if (dpSha.isNotEmpty()) editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_PORTRAIT_SHA256_FMT, idx), dpSha)
                    if (dlSha.isNotEmpty()) editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_LANDSCAPE_SHA256_FMT, idx), dlSha)
                    editor.putFloat(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_ALPHA_FMT, idx), darkAlpha.toFloat())
                    editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_COLOR_FMT, idx), darkColor)
                    Log.d(TAG, "saveAutoPromoUrls: saved item[$idx] dark portrait=$dp sha=$dpSha, alpha=$darkAlpha, color=$darkColor")
                }
                
                // Сохраняем external_url
                val externalUrl = item.optString("external_url", "").takeIf { it.isNotEmpty() }
                if (externalUrl != null) {
                    editor.putString(String.format(java.util.Locale.US, KEY_ACTIVE_EXTERNAL_URL_FMT, idx), externalUrl)
                    Log.d(TAG, "saveAutoPromoUrls: saved item[$idx] external_url=$externalUrl")
                }
            }
            
            // 4. Инкрементируем индекс ротации и выбираем следующий item
            val currentIndex = prefs.getInt(KEY_ROTATION_INDEX, 0)
            val activeCount = activeItems.size
            
            // Если это первый запуск после установки (индекс 0 и ещё не было сохранений)
            val wasRotatedBefore = prefs.contains(KEY_LAST_ROTATION_DATE)
            
            // Нормализуем индекс на случай если количество активных items изменилось
            val normalizedIndex = if (activeCount > 0) currentIndex % activeCount else 0
            
            // Вычисляем новый индекс ротации
            var newIndex = 0
            if (!wasRotatedBefore) {
                // Первый запуск — показываем первый item (индекс 0)
                editor.putInt(KEY_ROTATION_INDEX, 0)
                editor.putLong(KEY_LAST_ROTATION_DATE, System.currentTimeMillis())
                Log.d(TAG, "saveAutoPromoUrls: first run after install — using index 0")
            } else {
                // Последующие запуски — переключаем на следующий item
                newIndex = (normalizedIndex + 1) % activeCount
                editor.putInt(KEY_ROTATION_INDEX, newIndex)
                editor.putLong(KEY_LAST_ROTATION_DATE, System.currentTimeMillis())
                Log.d(TAG, "saveAutoPromoUrls: rotation index $normalizedIndex -> $newIndex (of $activeCount active items)")
            }
            
            // 5. Сохраняем данные в promo_prefs для PromoViewModel (окно "Реклама" в настройках)
            val promoPrefsForVm = context.getSharedPreferences("promo_prefs", 0)
            val vmEditor = promoPrefsForVm.edit()
            
            // Для PromoViewModel показываем текущий активный item (по новому индексу)
            val currentActiveItem = activeItems[newIndex]
            val currentThemes = currentActiveItem.optJSONObject("themes")
            if (currentThemes != null) {
                val currentLight = currentThemes.optJSONObject("light")
                val currentDark = currentThemes.optJSONObject("dark")
                
                if (currentLight != null) {
                    val lp = currentLight.optString("portrait_img", "")
                    val ll = currentLight.optString("landscape_img", "")
                    val lightAlpha = currentLight.optDouble("alpha", 0.25)
                    val lightColor = currentLight.optString("color", "#808080")
                    if (lp.isNotEmpty()) vmEditor.putString("preview_light_portrait_url", lp)
                    if (ll.isNotEmpty()) vmEditor.putString("preview_light_landscape_url", ll)
                    vmEditor.putFloat("preview_light_alpha", lightAlpha.toFloat())
                    vmEditor.putString("preview_light_color", lightColor)
                    Log.d(TAG, "saveAutoPromoUrls: promo_prefs current item[$newIndex] light portrait=$lp, alpha=$lightAlpha, color=$lightColor")
                }
                if (currentDark != null) {
                    val dp = currentDark.optString("portrait_img", "")
                    val dl = currentDark.optString("landscape_img", "")
                    val darkAlpha = currentDark.optDouble("alpha", 0.25)
                    val darkColor = currentDark.optString("color", "#808080")
                    if (dp.isNotEmpty()) vmEditor.putString("preview_dark_portrait_url", dp)
                    if (dl.isNotEmpty()) vmEditor.putString("preview_dark_landscape_url", dl)
                    vmEditor.putFloat("preview_dark_alpha", darkAlpha.toFloat())
                    vmEditor.putString("preview_dark_color", darkColor)
                    Log.d(TAG, "saveAutoPromoUrls: promo_prefs current item[$newIndex] dark portrait=$dp, alpha=$darkAlpha, color=$darkColor")
                }
                
                val externalUrl = currentActiveItem.optString("external_url", "").takeIf { it.isNotEmpty() }
                if (externalUrl != null) {
                    vmEditor.putString("external_url", externalUrl)
                    Log.d(TAG, "saveAutoPromoUrls: promo_prefs current item[$newIndex] external_url=$externalUrl")
                    
                    // Также сохраняем в promo_prefs для AdBannerDialog
                    val promoPrefs = context.getSharedPreferences("promo_prefs", 0)
                    promoPrefs.edit().putString("external_url", externalUrl).apply()
                    Log.d(TAG, "saveAutoPromoUrls: saved external_url to promo_prefs")
                }
                
                // Сохраняем placement_from/placement_to из текущего item
                val placementFrom = currentActiveItem.optString("placement_from", "")
                val placementTo = currentActiveItem.optString("placement_to", "")
                if (placementFrom.isNotEmpty()) vmEditor.putString("placement_from", placementFrom)
                if (placementTo.isNotEmpty()) vmEditor.putString("placement_to", placementTo)
            }
            vmEditor.apply()
            Log.d(TAG, "Saved promo_prefs for PromoViewModel")
            
            editor.apply()
            Log.d(TAG, "Saved auto promo URLs to prefs with rotation (active items: ${activeItems.size}, current index: $newIndex)")
            
            // Обновить все баннеры на экране с новым rotationIndex
            try {
                org.solplatform.solsip.promo.ui.PromoBannerView.refreshAll()
                Log.d(TAG, "Banner views refreshed with new rotation index")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to refresh banner views: ${e.message}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save auto promo URLs: ${e.message}", e)
        }
    }

    /**
     * Каскадный поиск JSON от deepest к shallowest.
     */
    private suspend fun tryLoadCascade(
        countryCode: String,
        regionCode: Int,
        cityId: String,
        postalCode: String?
    ): PromoResult? {
        // 1. postal_code level: promo/{CC}/{REG}/{CityId}/{PostalCode}.json
        if (!postalCode.isNullOrBlank()) {
            val result = tryLoadJson("$BASE_URL/$countryCode/$regionCode/$cityId/$postalCode.json")
            if (result != null) return result
        }

        // 2. city level: promo/{CC}/{REG}/{CityId}.json
        val cityResult = tryLoadJson("$BASE_URL/$countryCode/$regionCode/$cityId.json")
        if (cityResult != null) return cityResult

        // 3. region level: promo/{CC}/{REG}.json
        val regionResult = tryLoadJson("$BASE_URL/$countryCode/$regionCode.json")
        if (regionResult != null) return regionResult

        // 4. country level: promo/{CC}.json
        val countryResult = tryLoadJson("$BASE_URL/$countryCode.json")
        if (countryResult != null) return countryResult

        // 5. world level: promo/WORLD.json
        return tryLoadJson("$BASE_URL/WORLD.json")
    }

    /**
     * Загрузить JSON с указанного URL.
     */
    private suspend fun tryLoadJson(urlStr: String): PromoResult? = withContext(Dispatchers.IO) {
        runCatching {
            Log.d(TAG, "Loading promo JSON: $urlStr")
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 10000
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.d(TAG, "HTTP $code for $urlStr — skipping")
                conn.disconnect()
                null
            } else {
                val text = conn.inputStream.bufferedReader().readText()
                conn.disconnect()
                // Логгируем загруженный JSON (первые 500 символов)
                Log.d(TAG, "Loaded JSON from $urlStr (${text.length} chars): ${text.take(500)}")
                parsePromoJson(text, urlStr)
            }
        }.getOrElse { e ->
            Log.w(TAG, "Failed to load $urlStr: ${e.message}")
            null
        }
    }

    /**
     * Распарсить JSON промо и выбрать первый актуальный item.
     * Актуальный = placement_from пустой или <= now И placement_to пустой или >= now.
     */
    private fun parsePromoJson(text: String, urlStr: String): PromoResult? {
        return try {
            val json = JSONObject(text)
            val items = json.optJSONArray("items") ?: JSONArray()
            val selectedItemId = selectFirstActiveItem(items)
            PromoResult(
                level = json.optString("level", ""),
                countryCode = json.optString("country_code", ""),
                regionCode = json.optString("region_code", ""),
                cityId = json.optString("city_id", ""),
                regionName = json.optString("region_name", "").takeIf { it.isNotEmpty() },
                cityName = json.optString("city_name", "").takeIf { it.isNotEmpty() },
                items = items,
                selectedItemId = selectedItemId
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse promo JSON from $urlStr: ${e.message}", e)
            null
        }
    }

    /**
     * Выбрать первый актуальный item из массива.
     * Актуальный = placement_from пустой или <= now И placement_to пустой или >= now.
     * Если ни один не актуален — возвращаем null (fallback: первый item).
     */
    private fun selectFirstActiveItem(items: JSONArray): String? {
        val now = System.currentTimeMillis()
        for (i in 0 until items.length()) {
            try {
                val item = items.getJSONObject(i)
                val placementFrom = item.optString("placement_from", "").trim()
                val placementTo = item.optString("placement_to", "").trim()
                val itemId = item.optString("id", "")

                val fromOk = placementFrom.isEmpty() || parseUtcTimestamp(placementFrom) <= now
                val toOk = placementTo.isEmpty() || parseUtcTimestamp(placementTo) >= now

                if (fromOk && toOk) {
                    Log.d(TAG, "selectFirstActiveItem: selected item=$itemId (from=$placementFrom, to=$placementTo)")
                    return itemId
                } else {
                    Log.d(TAG, "selectFirstActiveItem: item=$itemId skipped (fromOk=$fromOk, toOk=$toOk)")
                }
            } catch (e: Exception) {
                Log.w(TAG, "selectFirstActiveItem: failed to parse item at index $i")
            }
        }
        Log.w(TAG, "selectFirstActiveItem: no active item found, returning null")
        return null
    }

    /**
     * Парсить UTC timestamp из ISO 8601 строки.
     * Формат: "2026-11-16T00:00:00Z" или "2026-11-16T00:00:00+00:00"
     */
    private fun parseUtcTimestamp(isoString: String): Long {
        return try {
            val cleaned = isoString.trim()
            val formatter = java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME
            java.time.LocalDateTime.parse(cleaned.replace("Z", "+00:00"), formatter)
                .atZone(java.time.ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        } catch (e: Exception) {
            Log.w(TAG, "parseUtcTimestamp: failed to parse '$isoString': ${e.message}")
            0L
        }
    }
}
