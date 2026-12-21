package org.solplatform.solsip.promo.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.AttributeSet
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.RequiresApi
import coil3.load
import coil3.request.crossfade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import org.linphone.R
import org.linphone.core.admin.AdminApiClient
import org.solplatform.solsip.promo.sha256.expectedSha256
import java.lang.ref.WeakReference

class PromoBannerView
    @JvmOverloads
    constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    companion object {
        private const val TAG = "[PromoBannerView]"

        // Реестр активных баннеров для обновления после загрузки JSON
        private val activeBanners = mutableSetOf<WeakReference<PromoBannerView>>()

        /**
         * Обновить все видимые баннеры с новым rotationIndex.
         * Вызывать после того, как JSON загружен и индекс обновлён.
         * Безопасно вызывается из фонового потока — использует View.post().
         */
        @RequiresApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
        fun refreshAll() {
            Log.i(TAG, "refreshAll() called, activeBanners.size=${activeBanners.size}")
            val iterator = activeBanners.iterator()
            var refreshed = 0
            while (iterator.hasNext()) {
                val ref = iterator.next()
                val banner = ref.get()
                if (banner == null || !banner.isAttachedToWindow) {
                    iterator.remove()
                } else {
                    // Безопасный вызов из фонового потока — post на main thread
                    banner.post {
                        loadPromo(banner)
                        refreshed++
                    }
                }
            }
            Log.i(TAG, "refreshAll() queued, refreshed=$refreshed")
        }

        private fun register(view: PromoBannerView) {
            activeBanners.add(WeakReference(view))
        }

        private fun unregister(view: PromoBannerView) {
            activeBanners.removeAll { it.get() == null || it.get() == view }
        }

        // Автоподгружаемая реклама — отдельный префс от Promo-окна
        private const val AUTO_PROMO_PREFS = "auto_promo_prefs"
        private const val KEY_ACTIVE_COUNT = "auto_active_count"
        private const val KEY_ROTATION_INDEX = "auto_rotation_index"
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
        
        // Скрыть рекламу на 24 часа
        private const val PREFS_NAME = "promo_prefs"
        private const val KEY_AD_HIDE_UNTIL = "ad_hide_until"
        
        // Дата последней ротации (проверка что JSON загружен для сегодня)
        private const val KEY_LAST_ROTATION_DATE = "auto_last_rotation_date"
        
        // Ключи для ручных картинок (из promo_prefs)
        private const val KEY_PREVIEW_LIGHT_PORTRAIT_URL = "preview_portrait_url"
        private const val KEY_PREVIEW_LIGHT_LANDSCAPE_URL = "preview_landscape_url"
        private const val KEY_PREVIEW_DARK_PORTRAIT_URL = "preview_night_portrait_url"
        private const val KEY_PREVIEW_DARK_LANDSCAPE_URL = "preview_night_landscape_url"
        private const val KEY_PREVIEW_LIGHT_ALPHA = "preview_light_alpha"
        private const val KEY_PREVIEW_DARK_ALPHA = "preview_dark_alpha"
        
        // Session flag: manual images priority (NOT persisted — resets on app restart)
        private var _manualPriority = false
        val manualPriority: Boolean get() = _manualPriority

        fun setManualPriority(enabled: Boolean) {
            _manualPriority = enabled
            Log.i(TAG, "setManualPriority: $enabled (session-only, resets on app restart)")
        }

        @RequiresApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
        private fun isLandscape(context: Context): Boolean {
            val orientation = context.resources.configuration.orientation
            return orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }

        @RequiresApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
        private fun isNightMode(context: Context): Boolean {
            val mode = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
        }

        /**
         * Маппинг alpha → drawable overlay.
         * Согласно PROMO_TRANSPARENCY.md:
         * 25% → _25_transparent, 35% → _35_transparent, ..., 85% → _85_transparent
         * else → solid
         */
        @RequiresApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
        private fun getCanvasOverlayDrawableRes(alpha: Float, isNight: Boolean): Int {
            return when {
                alpha <= 0.20f -> R.drawable.color_main2_000_25_transparent
                alpha <= 0.30f -> R.drawable.color_main2_000_35_transparent
                alpha <= 0.40f -> R.drawable.color_main2_000_45_transparent
                alpha <= 0.60f -> R.drawable.color_main2_000_55_transparent
                alpha <= 0.70f -> R.drawable.color_main2_000_65_transparent
                alpha <= 0.80f -> R.drawable.color_main2_000_75_transparent
                alpha <= 0.85f -> R.drawable.color_main2_000_85_transparent
                else -> R.drawable.color_main2_000_solid
            }
        }

        private fun isValidImageUrl(url: String): Boolean {
            return try {
                val uri = Uri.parse(url)
                uri.scheme?.let { it == "http" || it == "https" } == true &&
                    uri.host != null && uri.host!!.isNotEmpty()
            } catch (e: Exception) {
                false
            }
        }

        /**
         * Получить URL изображения для текущей темы и ориентации.
         * Читаем из auto_promo_prefs (автоподгружаемая реклама) с учётом ротации.
         */
        @RequiresApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
        fun getImageUrlForTheme(context: Context): String? {
            val landscape = isLandscape(context)
            val isNight = isNightMode(context)
            
            val prefs = context.getSharedPreferences(AUTO_PROMO_PREFS, 0)
            var rotationIndex = prefs.getInt(KEY_ROTATION_INDEX, 0)
            val activeCount = prefs.getInt(KEY_ACTIVE_COUNT, 0)
            
            // Если реклама ещё не загружена, возвращаем null
            if (activeCount == 0) {
                Log.d(TAG, "getImageUrlForTheme: promo not loaded yet, skipping (activeCount=0)")
                return null
            }
            
            // Нормализуем индекс на случай если количество активных items изменилось
            if (activeCount > 0 && rotationIndex >= activeCount) {
                rotationIndex = rotationIndex % activeCount
                Log.w(TAG, "getImageUrlForTheme: rotationIndex $rotationIndex >= activeCount $activeCount, normalized to $rotationIndex")
            }
            
            Log.d(TAG, "getImageUrlForTheme: rotationIndex=$rotationIndex, activeCount=$activeCount, night=$isNight, landscape=$landscape")
            
            if (activeCount == 0) {
                Log.w(TAG, "getImageUrlForTheme: no active items found")
                return null
            }
            
            return if (isNight) {
                if (landscape) {
                    prefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_LANDSCAPE_FMT, rotationIndex), "")
                } else {
                    prefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_PORTRAIT_FMT, rotationIndex), "")
                }
            } else {
                if (landscape) {
                    prefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_LANDSCAPE_FMT, rotationIndex), "")
                } else {
                    prefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_PORTRAIT_FMT, rotationIndex), "")
                }
            }?.trim()?.let { if (it.isNotEmpty()) it else null }
        }

        @RequiresApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
        fun loadPromo(view: PromoBannerView) {
            val prefs = view.context.getSharedPreferences(PREFS_NAME, 0)
            val autoPrefs = view.context.getSharedPreferences(AUTO_PROMO_PREFS, 0)
            
            // Проверка: если реклама скрыта на 24 часа — скрываем баннер
            val hideUntil = prefs.getLong(KEY_AD_HIDE_UNTIL, 0L)
            if (System.currentTimeMillis() < hideUntil) {
                Log.i(TAG, "loadPromo: ad is hidden, hiding banner")
                val imageView = view.findViewById<ImageView>(R.id.promo_banner_image)
                val overlay = view.findViewById<View>(R.id.promo_banner_overlay)
                if (imageView != null) imageView.visibility = View.GONE
                if (overlay != null) overlay.visibility = View.GONE
                view.setBackgroundResource(R.drawable.color_main2_000_solid)
                return
            }

            val landscape = isLandscape(view.context)
            val orientation = if (landscape) "landscape" else "portrait"
            val isNight = isNightMode(view.context)
            val isDark = if (isNight) "dark" else "light"

            Log.i(TAG, "loadPromo START: orientation=$orientation, theme=$isDark")

            val imageView = view.findViewById<ImageView>(R.id.promo_banner_image)
            if (imageView == null) {
                Log.e(TAG, "loadPromo: imageView not found")
                return
            }

            val overlay = view.findViewById<View>(R.id.promo_banner_overlay)
            if (overlay == null) {
                Log.e(TAG, "loadPromo: overlay not found")
                return
            }

            // Читаем URL: если manualPriority=true → ручные картинки из promo_prefs, иначе → рекламные из auto_promo_prefs
            val useManual = _manualPriority
            val manualPrefs = view.context.getSharedPreferences(PREFS_NAME, 0)
            
            // Получаем текущий индекс ротации
            var rotationIndex = autoPrefs.getInt(KEY_ROTATION_INDEX, 0)
            val activeCount = autoPrefs.getInt(KEY_ACTIVE_COUNT, 0)
            
            // Если реклама ещё не загружена — скрываем баннер до загрузки JSON
            if (!useManual && activeCount == 0) {
                Log.i(TAG, "loadPromo: promo not loaded yet, hiding banner (activeCount=0)")
                val imageView = view.findViewById<ImageView>(R.id.promo_banner_image)
                val overlay = view.findViewById<View>(R.id.promo_banner_overlay)
                if (imageView != null) imageView.visibility = View.GONE
                if (overlay != null) overlay.visibility = View.GONE
                view.setBackgroundResource(R.drawable.color_main2_000_solid)
                return
            }
            
            // Нормализуем индекс на случай если количество активных items изменилось
            if (activeCount > 0 && rotationIndex >= activeCount) {
                rotationIndex = rotationIndex % activeCount
                Log.w(TAG, "loadPromo: rotationIndex $rotationIndex >= activeCount $activeCount, normalized to $rotationIndex")
            }
            
            Log.d(TAG, "loadPromo: rotationIndex=$rotationIndex, activeCount=$activeCount")
            
            val previewUrl = if (useManual) {
                // Ручные картинки из promo_prefs
                Log.i(TAG, "loadPromo: using MANUAL images from promo_prefs")
                if (isNight) {
                    if (landscape) {
                        manualPrefs.getString(KEY_PREVIEW_DARK_LANDSCAPE_URL, "")
                    } else {
                        manualPrefs.getString(KEY_PREVIEW_DARK_PORTRAIT_URL, "")
                    }
                } else {
                    if (landscape) {
                        manualPrefs.getString(KEY_PREVIEW_LIGHT_LANDSCAPE_URL, "")
                    } else {
                        manualPrefs.getString(KEY_PREVIEW_LIGHT_PORTRAIT_URL, "")
                    }
                }
            } else {
                // Рекламные картинки из auto_promo_prefs с учётом ротации
                Log.i(TAG, "loadPromo: using AUTO promo images from auto_promo_prefs (rotation index: $rotationIndex)")
                if (isNight) {
                    if (landscape) {
                        autoPrefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_LANDSCAPE_FMT, rotationIndex), "")
                    } else {
                        autoPrefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_PORTRAIT_FMT, rotationIndex), "")
                    }
                } else {
                    if (landscape) {
                        autoPrefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_LANDSCAPE_FMT, rotationIndex), "")
                    } else {
                        autoPrefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_PORTRAIT_FMT, rotationIndex), "")
                    }
                }
            }?.trim()
            
            // Получаем ожидаемый SHA256 для проверки целостности
            val expectedSha256 = if (!useManual) {
                val shaKey = if (isNight) {
                    if (landscape) {
                        String.format(java.util.Locale.US, KEY_ACTIVE_DARK_LANDSCAPE_SHA256_FMT, rotationIndex)
                    } else {
                        String.format(java.util.Locale.US, KEY_ACTIVE_DARK_PORTRAIT_SHA256_FMT, rotationIndex)
                    }
                } else {
                    if (landscape) {
                        String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_LANDSCAPE_SHA256_FMT, rotationIndex)
                    } else {
                        String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_PORTRAIT_SHA256_FMT, rotationIndex)
                    }
                }
                autoPrefs.getString(shaKey, "")?.trim()
            } else {
                null
            }

            Log.i(TAG, "loadPromo: selected URL=$previewUrl ($isDark, $orientation)")
            Log.d(TAG, "loadPromo: expected SHA256=${expectedSha256?.take(16)}...")

            if (previewUrl.isNullOrEmpty()) {
                imageView.visibility = View.GONE
                overlay.visibility = View.GONE
                view.setBackgroundResource(R.drawable.color_main2_000_solid)
                Log.w(TAG, "loadPromo: URL is empty or null, hiding image")
                return
            }

            if (!isValidImageUrl(previewUrl)) {
                imageView.visibility = View.GONE
                overlay.visibility = View.GONE
                view.setBackgroundResource(R.drawable.color_main2_000_solid)
                Log.e(TAG, "loadPromo: invalid URL format: $previewUrl")
                return
            }

            // Проверяем — если уже загружаем этот URL — не дублируем
            val currentTag = imageView.tag
            if (currentTag is String && currentTag == previewUrl) {
                Log.d(TAG, "loadPromo: same url already loading, skipping")
                return
            }

            // Применяем overlay (прозрачность + цвет) с учётом ротации
            try {
                val alpha = if (useManual) {
                    if (isNight) {
                        manualPrefs.getFloat(KEY_PREVIEW_DARK_ALPHA, 0.25f)
                    } else {
                        manualPrefs.getFloat(KEY_PREVIEW_LIGHT_ALPHA, 0.25f)
                    }
                } else {
                    // Рекламные картинки с учётом ротации
                    if (isNight) {
                        autoPrefs.getFloat(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_ALPHA_FMT, rotationIndex), 0.25f)
                    } else {
                        autoPrefs.getFloat(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_ALPHA_FMT, rotationIndex), 0.25f)
                    }
                }
                val overlayRes = getCanvasOverlayDrawableRes(alpha, isNight)
                overlay.setBackgroundResource(overlayRes)
                
                val colorStr = if (useManual) {
                    if (isNight) {
                        manualPrefs.getString("preview_dark_color", "")
                    } else {
                        manualPrefs.getString("preview_light_color", "")
                    }
                } else {
                    // Рекламные картинки с учётом ротации
                    if (isNight) {
                        autoPrefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_DARK_COLOR_FMT, rotationIndex), "")
                    } else {
                        autoPrefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_LIGHT_COLOR_FMT, rotationIndex), "")
                    }
                }?.takeIf { it.isNotEmpty() }
                
                if (!colorStr.isNullOrEmpty()) {
                    try {
                        val color = android.graphics.Color.parseColor(colorStr)
                        overlay.background?.setTint(color)
                        Log.i(TAG, "loadPromo: color overlay applied color=$colorStr alpha=$alpha")
                    } catch (e: Exception) {
                        Log.w(TAG, "loadPromo: invalid color $colorStr: ${e.message}")
                    }
                }
                
                overlay.visibility = View.VISIBLE
            } catch (e: Exception) {
                Log.e(TAG, "loadPromo: overlay apply failed: ${e.message}", e)
                overlay.visibility = View.VISIBLE
            }

            // Загружаем изображение
            Log.i(TAG, "executeLoad: loading url=$previewUrl")
            
            // Помечаем что этот URL загружается
            imageView.tag = previewUrl
            imageView.visibility = View.VISIBLE

            // Строгая проверка: нет хеша → сразу скрываем баннер
            if (expectedSha256.isNullOrBlank()) {
                Log.e(TAG, "executeLoad: expectedSha256 is empty → hide banner (strict mode)")
                imageView.visibility = View.GONE
                overlay.visibility = View.GONE
                view.setBackgroundResource(R.drawable.color_main2_000_solid)
                imageView.tag = null
                return
            }

            imageView.load(previewUrl) {
                crossfade(false)
                expectedSha256(expectedSha256)
                listener(
                    onSuccess = { _, _ ->
                        Log.i(TAG, "executeLoad: image loaded + SHA256 verified, url=$previewUrl")
                    },
                    onError = { _, result ->
                        val error = result.throwable
                        val errorMsg = error?.message ?: error?.toString() ?: "unknown"
                        val errorType = error?.javaClass?.simpleName ?: "none"
                        Log.e(TAG, "executeLoad: FAILED url=$previewUrl, error_type=$errorType, error=$errorMsg")
                        imageView.visibility = View.GONE
                        overlay.visibility = View.GONE
                        view.setBackgroundResource(R.drawable.color_main2_000_solid)
                        imageView.tag = null
                    }
                )
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        register(this)
    }

    override fun onDetachedFromWindow() {
        unregister(this)
        findViewById<ImageView>(R.id.promo_banner_image)?.tag = null
        super.onDetachedFromWindow()
    }

    init {
        LayoutInflater.from(context).inflate(R.layout.promo_banner_view, this, true)
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        visibility = View.VISIBLE
        
        // Клик по баннеру — открываем external_url текущего rotated item + трекинг
        setOnClickListener {
            val autoPrefs = context.getSharedPreferences(AUTO_PROMO_PREFS, 0)
            var rotationIndex = autoPrefs.getInt(KEY_ROTATION_INDEX, 0)
            val activeCount = autoPrefs.getInt(KEY_ACTIVE_COUNT, 0)
            
            // Нормализуем индекс на случай если количество активных items изменилось
            if (activeCount > 0 && rotationIndex >= activeCount) {
                rotationIndex = rotationIndex % activeCount
                Log.w(TAG, "Banner click: rotationIndex $rotationIndex >= activeCount $activeCount, normalized to $rotationIndex")
            }
            
            val url = autoPrefs.getString(String.format(java.util.Locale.US, KEY_ACTIVE_EXTERNAL_URL_FMT, rotationIndex), "")?.takeIf {
                it.isNotEmpty()
            }
            if (!url.isNullOrEmpty()) {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    context.startActivity(intent)
                    Log.i(TAG, "Banner clicked: opening URL=$url (rotation index: $rotationIndex)")
                    
                    // Трекинг клика
                    try {
                        val coreContext = (context as? org.linphone.core.CoreContext)
                        if (coreContext != null) {
                            val domain = coreContext.core.defaultAccount?.params?.identityAddress?.domain ?: "sip.xdexboard.com"
                            val catalogEntry = org.linphone.core.dns.DomainCatalogController.loadEntry(domain)
                            val endpoint = org.linphone.core.admin.AdminEndpointResolver.forAccount(domain, catalogEntry)
                            
                            // Загружаем geo-данные из promo_prefs
                            val prefs = context.getSharedPreferences("promo_prefs", 0)
                            val country = prefs.getString("geo_country", "") ?: ""
                            val regionId = prefs.getInt("geo_region_id", 0)
                            val region = prefs.getString("geo_region", "") ?: ""
                            val cityId = prefs.getInt("geo_city_id", 0)
                            val city = prefs.getString("geo_city", "") ?: ""
                            
                            if (country.isNotEmpty()) {
                                GlobalScope.launch(Dispatchers.IO) {
                                    try {
                                        AdminApiClient.sendPromoClick(
                                            endpoint,
                                            country,
                                            regionId,
                                            region,
                                            cityId,
                                            city,
                                            domain
                                        )
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Promo click tracking failed: ${e.message}")
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Promo click tracking failed: ${e.message}")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to open URL: $url", e)
                }
            }
        }
    }
}
