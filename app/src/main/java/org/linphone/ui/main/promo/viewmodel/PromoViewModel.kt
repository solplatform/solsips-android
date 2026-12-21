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
package org.linphone.ui.main.promo.viewmodel

import android.net.Uri
import android.view.View
import java.util.Calendar
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.linphone.LinphoneApplication
import org.linphone.R
import org.linphone.core.Address
import org.linphone.core.ChatRoom
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.ChatMessage
import android.util.Log
import org.linphone.ui.GenericViewModel
import org.linphone.ui.main.promo.PromoJsonLoader
import org.linphone.ui.main.promo.geo.PromoGeoLocationManager
import org.linphone.core.admin.AdminApiClient
import org.linphone.core.admin.AdminEndpointResolver
import org.linphone.core.dns.DomainCatalogController
import org.linphone.ui.main.viewmodel.SharedMainViewModel
import org.linphone.utils.Event
import org.json.JSONArray
import org.json.JSONObject

class PromoViewModel : GenericViewModel() {
    companion object {
        private const val TAG = "[Promo ViewModel]"

        private const val PREFS_NAME = "promo_prefs"
        
        // Light подсекция
        private const val KEY_PREVIEW_LIGHT_PORTRAIT_URL = "preview_light_portrait_url"
        private const val KEY_PREVIEW_LIGHT_LANDSCAPE_URL = "preview_light_landscape_url"
        private const val KEY_PREVIEW_LIGHT_ALPHA = "preview_light_alpha"
        private const val KEY_PREVIEW_LIGHT_COLOR = "preview_light_color"
        
        // Dark подсекция
        private const val KEY_PREVIEW_DARK_PORTRAIT_URL = "preview_dark_portrait_url"
        private const val KEY_PREVIEW_DARK_LANDSCAPE_URL = "preview_dark_landscape_url"
        private const val KEY_PREVIEW_DARK_ALPHA = "preview_dark_alpha"
        private const val KEY_PREVIEW_DARK_COLOR = "preview_dark_color"
        
        // Placement
        private const val KEY_PLACEMENT_CONTACT = "placement_contact"
        private const val KEY_PLACEMENT_FROM = "placement_from"
        private const val KEY_PLACEMENT_TO = "placement_to"
        private const val KEY_PLACEMENT_ALPHA = "placement_alpha"
        
        // Promo settings
        private const val KEY_EXTERNAL_URL = "external_url"
        private const val KEY_EMOJI_BUTTON_TEXT = "emoji_button_text"
        private const val KEY_EMOJI_SIZE_SP = "emoji_size_sp"
        private const val KEY_EMOJI_MIRRORED = "emoji_mirrored"
        private const val KEY_EMOJI_HORIZONTAL_OFFSET = "emoji_horizontal_offset"
        
        private const val KEY_POSTAL_CODE = "postal_code"
        
        // Geo location
        private const val KEY_GEO_COUNTRY = "geo_country"
        private const val KEY_GEO_REGION = "geo_region"
        private const val KEY_GEO_CITY = "geo_city"

        // Session flag: manual images priority (NOT persisted — resets on app restart)
        private const val KEY_SESSION_MANUAL_PRIORITY = "session_manual_priority"
    }

    /** Session-level flag: если true → ручные картинки приоритетны перед рекламой.
     *  Флаг НЕ сохраняется — сбрасывается при каждом запуске приложения. */
    private var _manualPriority = false
    val manualPriority: Boolean
        get() = _manualPriority

    /** Установить приоритет ручных картинок (session-only). */
    fun setManualPriority(enabled: Boolean) {
        _manualPriority = enabled
        Log.i(TAG, "setManualPriority: $enabled (session-only, will reset on app restart)")
    }

    // Access sharedViewModel through fragment
    private var _sharedViewModel: SharedMainViewModel? = null

    internal fun setSharedViewModel(vm: SharedMainViewModel) {
        _sharedViewModel = vm
    }

    private val sharedViewModel: SharedMainViewModel
        get() = _sharedViewModel ?: throw IllegalStateException("sharedViewModel not set. Call setSharedViewModel() before using this ViewModel")

    // --- Section 1: Размещение рекламы ---
    val placementContact = MutableLiveData<String>("")
    val placementCountry = MutableLiveData<String>("")
    val placementRegionCode = MutableLiveData<String>("")
    val placementRegion = MutableLiveData<String>("")
    val placementCityId = MutableLiveData<String>("")
    val placementCity = MutableLiveData<String>("")
    val placementPostalCode = MutableLiveData<String?>("")
    val placementFrom = MutableLiveData<String>("")
    val placementTo = MutableLiveData<String>("")
    val placementAlpha = MutableLiveData<Float>(0.25f)

    // --- Section 2: Предварительный просмотр — Light подсекция ---
    val previewLightPortraitUrl = MutableLiveData<String>("")
    val previewLightLandscapeUrl = MutableLiveData<String>("")
    val previewLightAlpha = MutableLiveData<Float>(0.25f)
    val previewLightColor = MutableLiveData<String>("#808080")
    
    // --- Section 2: Предварительный просмотр — Dark подсекция ---
    val previewDarkPortraitUrl = MutableLiveData<String>("")
    val previewDarkLandscapeUrl = MutableLiveData<String>("")
    val previewDarkAlpha = MutableLiveData<Float>(0.25f)
    val previewDarkColor = MutableLiveData<String>("#808080")
    
    // --- Common ---
    val previewImageUrl = MutableLiveData<String>("")
    
    val showPromoMenu = MutableLiveData<Boolean>()
    
    // --- Рекламный баннер: настройки ---
    val externalUrl = MutableLiveData<String>("")
    
    // --- Кнопка открытия рекламы ---
    val emojiButtonText = MutableLiveData<String>("🎞️")
    val emojiSizeSp = MutableLiveData<Int>(45)
    val emojiMirrored = MutableLiveData<Boolean>(false)
    val emojiHorizontalOffset = MutableLiveData<Int>(0)

    // --- Toast events ---
    val previewAppliedEvent: MutableLiveData<Event<Unit>> by lazy { MutableLiveData() }
    val appSentEvent: MutableLiveData<Event<Unit>> by lazy { MutableLiveData() }
    val appErrorEvent: MutableLiveData<Event<Int>> by lazy { MutableLiveData() }

    // Incoming application event (from ads@sip.xdexboard.com)
    val incomingApplicationEvent: MutableLiveData<Event<PromoFormState>> by lazy { MutableLiveData() }

    // Есть ли хотя бы один аккаунт
    val hasAccounts: MutableLiveData<Boolean> by lazy { MutableLiveData(false) }

    // Current user is ads@sip.xdexboard.com
    val isAdsAccount: MutableLiveData<Boolean> by lazy { MutableLiveData(false) }

    // --- Геолокация ---
    private val geoManager: PromoGeoLocationManager by lazy {
        PromoGeoLocationManager(LinphoneApplication.coreContext.context, geoEndpoint)
    }
    val geoLoading = MutableLiveData<Boolean>(false)
    
    // Dropdown списки для каскадной загрузки (с ID)
    val countries = MutableLiveData<List<AdminApiClient.GeoCountry>>()
    val regions = MutableLiveData<List<AdminApiClient.GeoRegion>>()
    val cities = MutableLiveData<List<AdminApiClient.GeoCity>>()

    // Текущие ID для каскада
    private var currentCountryId: Int = 0
    private var currentRegionId: Int = 0

    /** Endpoint для вызова xmobile-admin (инициализируется лениво) */
    private val geoEndpoint: AdminApiClient.Endpoint by lazy {
        val coreContext = LinphoneApplication.coreContext
        val domain = coreContext.core.defaultAccount?.params?.identityAddress?.domain ?: "sip.xdexboard.com"
        AdminEndpointResolver.forAccount(domain, DomainCatalogController.loadEntry(domain))
    }

    // ===== GeoCascade: StateFlow-based cascade =====
    data class GeoUiState(
        val loading: Boolean = false,
        val countries: List<GeoCountry> = emptyList(),
        val regions: List<GeoRegion> = emptyList(),
        val cities: List<GeoCity> = emptyList(),
        val selectedCountryCode: String = "",
        val selectedRegionName: String = "",
        val selectedCityName: String = "",
        val selectedCountryId: Int = 0,
        val selectedRegionId: Int = 0,
        val selectedCityId: Int = 0,
        val geoReady: Boolean = false,
        val statsLoadedCountry: Boolean = false,
        val statsLoadedRegion: Boolean = false,
        val statsLoadedCity: Boolean = false
    )

    data class GeoCountry(val id: Int, val code: String)

    data class GeoRegion(val id: Int, val name: String)

    data class GeoCity(val id: Int, val name: String)

    /** Строка агрегированной статистики по одному дню */
    data class DailyPromoStats(
        val date: String,           // "YYYY-MM-DD"
        val dayName: String,        // "Пн", "Вт", ...
        val requestCount: Int
    )

    /** Полная недельная статистика */
    data class WeeklyPromoStats(
        val daily: List<DailyPromoStats>,  // по дням за неделю
        val totalRequests: Int,             // общее количество
        val avgPerDay: Double              // среднее в сутки
    )

    private val _geoState = MutableStateFlow(GeoUiState())
    val geoState: StateFlow<GeoUiState> = _geoState.asStateFlow()

    private var countriesJob: Job? = null
    private var regionsJob: Job? = null
    private var citiesJob: Job? = null
    private var geoJob: Job? = null
    private var countryStatsJob: Job? = null
    private var regionStatsJob: Job? = null
    private var cityStatsJob: Job? = null
    private var postalStatsJob: Job? = null

    private val manualCountryEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private val manualRegionEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private val manualCityEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)

    // ===== Отдельная статистика для каждого уровня гео =====
    private val _countryStats = MutableStateFlow<WeeklyPromoStats?>(null)
    val countryStats: StateFlow<WeeklyPromoStats?> = _countryStats.asStateFlow()

    private val _regionStats = MutableStateFlow<WeeklyPromoStats?>(null)
    val regionStats: StateFlow<WeeklyPromoStats?> = _regionStats.asStateFlow()

    private val _cityStats = MutableStateFlow<WeeklyPromoStats?>(null)
    val cityStats: StateFlow<WeeklyPromoStats?> = _cityStats.asStateFlow()

    private val _postalStats = MutableStateFlow<WeeklyPromoStats?>(null)
    val postalStats: StateFlow<WeeklyPromoStats?> = _postalStats.asStateFlow()

    init {
        viewModelScope.launch {
            manualCountryEvents.debounce(150).collect { code -> handleCountrySelected(code) }
        }
        viewModelScope.launch {
            manualRegionEvents.debounce(150).collect { name -> handleRegionSelected(name) }
        }
        viewModelScope.launch {
            manualCityEvents.debounce(100).collect { name -> handleCitySelected(name) }
        }
    }

    // Core listener for SIP MESSAGE
    private val coreListener = object : CoreListenerStub() {
        override fun onMessagesReceived(core: Core, chatRoom: ChatRoom, messages: Array<out ChatMessage>) {
            for (message in messages) {
                for (content in message.contents) {
                    if (content.isText) {
                        val text = content.utf8Text.orEmpty()
                        val formState = parseApplicationMessage(text)
                        if (formState != null) {
                            incomingApplicationEvent.postValue(Event(formState))
                        }
                        break
                    }
                }
            }
        }
    }

    init {
        val coreContext = org.linphone.LinphoneApplication.Companion.coreContext
        coreContext.postOnCoreThread { core ->
            core.addListener(coreListener)
            // Проверяем наличие аккаунтов
            hasAccounts.postValue(core.accountList.isNotEmpty())
            // Проверяем, что текущий пользователь — ads@sip.xdexboard.com
            isAdsAccount.postValue(coreContext.core.defaultAccount?.params?.identityAddress?.toString()?.contains("ads@") == true)
            showPromoMenu.postValue(LinphoneApplication.corePreferences.printLogsInLogcat)
            val account = core.defaultAccount
            val isAds = account?.params?.identityAddress?.asStringUriOnly() == "sip:ads@sip.xdexboard.com"
            isAdsAccount.postValue(isAds)
        }

        // Загрузка превью из prefs — Light
        val prefs = coreContext.context.getSharedPreferences(PREFS_NAME, 0)
        previewLightPortraitUrl.value = prefs.getString(KEY_PREVIEW_LIGHT_PORTRAIT_URL, "")
        previewLightLandscapeUrl.value = prefs.getString(KEY_PREVIEW_LIGHT_LANDSCAPE_URL, "")
        val savedLightAlpha = prefs.getFloat(KEY_PREVIEW_LIGHT_ALPHA, 0.25f)
        previewLightAlpha.value = savedLightAlpha
        previewLightColor.value = prefs.getString(KEY_PREVIEW_LIGHT_COLOR, "#808080")
        
        // Загрузка превью из prefs — Dark
        previewDarkPortraitUrl.value = prefs.getString(KEY_PREVIEW_DARK_PORTRAIT_URL, "")
        previewDarkLandscapeUrl.value = prefs.getString(KEY_PREVIEW_DARK_LANDSCAPE_URL, "")
        val savedDarkAlpha = prefs.getFloat(KEY_PREVIEW_DARK_ALPHA, 0.25f)
        previewDarkAlpha.value = savedDarkAlpha
        previewDarkColor.value = prefs.getString(KEY_PREVIEW_DARK_COLOR, "#808080")
        
        val savedPlacementAlpha = prefs.getFloat(KEY_PLACEMENT_ALPHA, 0.25f)
        placementAlpha.value = savedPlacementAlpha
        
        // Загрузка contact (email) из prefs
        val savedContact = prefs.getString(KEY_PLACEMENT_CONTACT, "") ?: ""
        if (savedContact.isNotEmpty()) {
            placementContact.value = savedContact
        }
        
        // Загрузка placementFrom и placementTo из prefs
        val savedFrom = prefs.getString(KEY_PLACEMENT_FROM, "") ?: ""
        if (savedFrom.isNotEmpty()) {
            placementFrom.value = savedFrom
        }
        val savedTo = prefs.getString(KEY_PLACEMENT_TO, "") ?: ""
        if (savedTo.isNotEmpty()) {
            placementTo.value = savedTo
        }
        
        // Загрузка настроек рекламного баннера
        externalUrl.value = prefs.getString(KEY_EXTERNAL_URL, "") ?: ""
        
        // Загрузка настроек кнопки рекламы
        val rawEmoji = prefs.getString(KEY_EMOJI_BUTTON_TEXT, "") ?: ""
        emojiButtonText.value = rawEmoji.takeIf { it.isNotEmpty() } ?: "🎞️"
        emojiSizeSp.value = prefs.getInt(KEY_EMOJI_SIZE_SP, 45)
        emojiMirrored.value = prefs.getBoolean(KEY_EMOJI_MIRRORED, false)
        emojiHorizontalOffset.value = prefs.getInt(KEY_EMOJI_HORIZONTAL_OFFSET, 0)

        // Геолокация инициализируется из PromoFragment после получения разрешения
    }

    override fun onCleared() {
        super.onCleared()
        val coreContext = org.linphone.LinphoneApplication.Companion.coreContext
        coreContext.postOnCoreThread { core ->
            core.removeListener(coreListener)
        }
    }

    /** Применить превью на этом устройстве — встраивает в 4 вкладки (8 ориентаций) */
    fun applyPreview(view: View) {
        val coreContext = org.linphone.LinphoneApplication.Companion.coreContext
        val prefs = coreContext.context.getSharedPreferences(PREFS_NAME, 0)

        // Если поле не пустое — сохраняем в prefs. Если пустое — стираем из prefs.
        val lightPortraitUrl = previewLightPortraitUrl.value?.trim() ?: ""
        val lightLandscapeUrl = previewLightLandscapeUrl.value?.trim() ?: ""
        val darkPortraitUrl = previewDarkPortraitUrl.value?.trim() ?: ""
        val darkLandscapeUrl = previewDarkLandscapeUrl.value?.trim() ?: ""

        val lightAlpha = previewLightAlpha.value ?: 0.25f
        val darkAlpha = previewDarkAlpha.value ?: 0.25f
        val lightColor = previewLightColor.value ?: "#808080"
        val darkColor = previewDarkColor.value ?: "#808080"

        val editor = prefs.edit()
        if (lightPortraitUrl.isNotEmpty()) {
            editor.putString(KEY_PREVIEW_LIGHT_PORTRAIT_URL, lightPortraitUrl)
        } else {
            editor.remove(KEY_PREVIEW_LIGHT_PORTRAIT_URL)
        }
        if (lightLandscapeUrl.isNotEmpty()) {
            editor.putString(KEY_PREVIEW_LIGHT_LANDSCAPE_URL, lightLandscapeUrl)
        } else {
            editor.remove(KEY_PREVIEW_LIGHT_LANDSCAPE_URL)
        }
        editor.putFloat(KEY_PREVIEW_LIGHT_ALPHA, lightAlpha)
        if (darkPortraitUrl.isNotEmpty()) {
            editor.putString(KEY_PREVIEW_DARK_PORTRAIT_URL, darkPortraitUrl)
        } else {
            editor.remove(KEY_PREVIEW_DARK_PORTRAIT_URL)
        }
        if (darkLandscapeUrl.isNotEmpty()) {
            editor.putString(KEY_PREVIEW_DARK_LANDSCAPE_URL, darkLandscapeUrl)
        } else {
            editor.remove(KEY_PREVIEW_DARK_LANDSCAPE_URL)
        }
        editor.putFloat(KEY_PREVIEW_DARK_ALPHA, darkAlpha)
        editor.putString(KEY_PREVIEW_LIGHT_COLOR, lightColor)
        editor.putString(KEY_PREVIEW_DARK_COLOR, darkColor)
        // Сохраняем настройки рекламного баннера
        val externalUrlVal = externalUrl.value?.trim() ?: ""
        if (externalUrlVal.isNotEmpty()) {
            editor.putString(KEY_EXTERNAL_URL, externalUrlVal)
        } else {
            editor.remove(KEY_EXTERNAL_URL)
        }
        editor.apply()
        saveButtonSettings()

        Log.i(TAG, "applyPreview: lightPortrait=$lightPortraitUrl, lightLandscape=$lightLandscapeUrl, darkPortrait=$darkPortraitUrl, darkLandscape=$darkLandscapeUrl, lightAlpha=$lightAlpha, darkAlpha=$darkAlpha")

        // Встраиваем превью на сеанс — используем light portrait как основную
        val imageUrl = if (lightPortraitUrl.isNotEmpty()) lightPortraitUrl else lightLandscapeUrl
        previewImageUrl.value = imageUrl

        // Показываем toast
        showGreenToast(R.string.promo_preview_embed_applied, R.drawable.star)
    }

    /** Отправить заявку через SIP MESSAGE — отправляем на sip:ads@sip.xdexboard.com */
    fun submitApplication() {
        // Проверяем что ОБЯЗАТЕЛЬНЫЕ поля заполнены (contact, from, to)
        val contact = placementContact.value?.trim() ?: ""
        val from = placementFrom.value?.trim() ?: ""
        val to = placementTo.value?.trim() ?: ""

        if (contact.isEmpty()) {
            showRedToast(R.string.promo_app_contact_hint, R.drawable.warning_circle)
            return
        }
        if (from.isEmpty()) {
            showRedToast(R.string.promo_placement_from_hint, R.drawable.warning_circle)
            return
        }
        if (to.isEmpty()) {
            showRedToast(R.string.promo_placement_to_hint, R.drawable.warning_circle)
            return
        }

        // Ждём готовности geoState (geo может определяться асинхронно)
        viewModelScope.launch {
            var attempts = 0
            while (geoState.value.selectedCountryCode.isEmpty() && attempts < 50) {
                delay(100)
                attempts++
            }
            
            // Country/region/city — country из geoState.selectedCountryCode, region и city — по ID
            val state = geoState.value
            val country = state.selectedCountryCode.trim()
            val regionCode = state.selectedRegionId.toString()
            val regionName = state.selectedRegionName
            val cityId = state.selectedCityId.toString()
            val cityName = state.selectedCityName
            
            // Формируем JSON заявки
            val alpha = placementAlpha.value ?: 0.25f
            val postalCode = placementPostalCode.value?.takeIf { it.isNotBlank() } ?: ""
            
            Log.i(TAG, "submitApplication: geoState country=$country regionId=$regionCode regionName=$regionName cityId=$cityId cityName=$cityName postalCode=$postalCode")
            Log.i(TAG, "submitApplication: contact=$contact from=$from to=$to")
            val message = buildApplicationMessage(
                contact, country, regionCode, regionName, cityId, cityName, postalCode, from, to, alpha,
                previewLightPortraitUrl.value ?: "",
                previewLightLandscapeUrl.value ?: "",
                previewLightAlpha.value ?: 0.25f,
                previewLightColor.value ?: "#808080",
                previewDarkPortraitUrl.value ?: "",
                previewDarkLandscapeUrl.value ?: "",
                previewDarkAlpha.value ?: 0.25f,
                previewDarkColor.value ?: "#808080",
                externalUrl.value ?: "",
                emojiButtonText.value ?: "🎞️",
                emojiSizeSp.value ?: 45,
                emojiMirrored.value ?: false,
                emojiHorizontalOffset.value ?: 0
            )
            
            Log.i(TAG, "submitApplication: full JSON message=$message")

            // Сохраняем email в prefs для автозаполнения
            try {
                val prefs = LinphoneApplication.coreContext.context.getSharedPreferences(PREFS_NAME, 0)
                prefs.edit().apply {
                    putString(KEY_PLACEMENT_CONTACT, contact)
                    putString(KEY_PLACEMENT_FROM, from)
                    putString(KEY_PLACEMENT_TO, to)
                }.apply()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save contact/from/to: ${e.message}")
            }

            // Отправляем как pending promo JSON — тот же механизм что и shareInChat
            sharedViewModel.pendingPromoJson = message
            sharedViewModel.pendingAdsDestination = "sip:ads@sip.xdexboard.com"

            // Открываем StartConversationFragment — он создаст чат с ads@ и отправит
            startConversationEvent.postValue(Event(Unit))
        }
    }

    /** Сформировать JSON заявки */
    fun buildApplicationMessage(
        contact: String,
        country: String,
        regionCode: String,
        regionName: String,
        cityId: String,
        cityName: String,
        postalCode: String,
        from: String,
        to: String,
        alpha: Float,
        // Section 2: Light превью
        previewLightPortraitUrl: String,
        previewLightLandscapeUrl: String,
        previewLightAlpha: Float,
        previewLightColor: String,
        // Section 3: Dark превью
        previewDarkPortraitUrl: String,
        previewDarkLandscapeUrl: String,
        previewDarkAlpha: Float,
        previewDarkColor: String,
        // Section 4: External URL
        externalUrl: String,
        // Section 5: Кнопка открытия рекламы
        emojiButtonText: String,
        emojiSizeSp: Int,
        emojiMirrored: Boolean,
        emojiHorizontalOffset: Int
    ): String {
        val json = JSONObject().apply {
            put("type", "promo_application")
            put("contact", contact)
            put("country", country)
            put("region_code", regionCode)
            put("region", regionName)
            put("city_id", cityId)
            put("city", cityName)
            put("postal_code", postalCode)
            put("placement_from", from)
            put("placement_to", to)
            put("alpha", alpha)
            put("preview_light_portrait_url", previewLightPortraitUrl)
            put("preview_light_landscape_url", previewLightLandscapeUrl)
            put("preview_light_alpha", previewLightAlpha)
            put("preview_light_color", previewLightColor)
            put("preview_dark_portrait_url", previewDarkPortraitUrl)
            put("preview_dark_landscape_url", previewDarkLandscapeUrl)
            put("preview_dark_alpha", previewDarkAlpha)
            put("preview_dark_color", previewDarkColor)
            put("external_url", externalUrl)
            put("emoji_button_text", emojiButtonText)
            put("emoji_size_sp", emojiSizeSp)
            put("emoji_mirrored", emojiMirrored)
            put("emoji_horizontal_offset", emojiHorizontalOffset)
        }
        return json.toString()
    }

    /** Получить SIP URI получателя заявки */
    private fun getAdsReceiverSipUri(): String? {
        val coreContext = LinphoneApplication.coreContext
        val account = coreContext.core.defaultAccount ?: return null
        val domain = account.params.identityAddress?.domain ?: return null

        return if (domain == "sip.xdexboard.com") {
            "sip:ads@sip.xdexboard.com"
        } else {
            null
        }
    }

    /** Разместить рекламу (заглушка для ads@sip.xdexboard.com) */
    fun placeAd(view: View) {
        // TODO: реализовать размещение рекламы
        showGreenToast(R.string.promo_place_ad_stub, R.drawable.star)
    }

    /** Поделиться — запустить окно «Новая беседа» */
    val startConversationEvent: MutableLiveData<Event<Unit>> by lazy { MutableLiveData() }

    fun shareInChat() {
        // Сохраняем contact из формы
        val contact = placementContact.value?.trim() ?: ""
        if (contact.isNotEmpty()) {
            try {
                val prefs = LinphoneApplication.coreContext.context.getSharedPreferences(PREFS_NAME, 0)
                prefs.edit().putString(KEY_PLACEMENT_CONTACT, contact).apply()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save contact: ${e.message}")
            }
        }
        // Ждём готовности geoState (geo может определяться асинхронно)
        viewModelScope.launch {
            // Ждём до 5 секунд пока geoState заполнится
            var attempts = 0
            while (geoState.value.selectedCountryCode.isEmpty() && attempts < 50) {
                delay(100)
                attempts++
            }
            startConversationEvent.postValue(Event(Unit))
        }
    }

    /** Отправить SIP MESSAGE через Linphone SDK */
    private suspend fun sendSipMessage(destination: String, message: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val coreContext = LinphoneApplication.coreContext
            val core = coreContext.core
            val account = core.defaultAccount ?: run {
                Log.e(TAG, "No default account")
                return@withContext false
            }

            Log.d(TAG, "Sending SIP MESSAGE to $destination, account=${account.params.identityAddress?.asStringUriOnly()}")

            // Найти чат-рум для адреса назначения
            val chatRoom = findOrCreateChatRoom(account, destination) ?: run {
                Log.e(TAG, "Failed to get chat room for $destination")
                return@withContext false
            }

            Log.d(TAG, "Chat room found: ${chatRoom.peerAddress?.asStringUriOnly()}")

            val chatMessage = chatRoom.createEmptyMessage()
            chatMessage.addUtf8TextContent(message)
            chatMessage.send()

            Log.d(TAG, "SIP MESSAGE sent to $destination successfully")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error sending SIP MESSAGE: ${e.message}", e)
            false
        }
    }

    /** Найти или создать чат-рум для адреса */
    private fun findOrCreateChatRoom(account: org.linphone.core.Account, destination: String): ChatRoom? {
        val core = account.core
        
        Log.d(TAG, "Searching for chat room with destination=$destination")
        
        // Ищем существующий чат-рум
        for (room in core.chatRooms) {
            if (room.account != account) continue
            val peerAddress = room.peerAddress
            Log.d(TAG, "Found room peer=${peerAddress?.asStringUriOnly()}, looking for=$destination")
            if (peerAddress != null && peerAddress.asStringUriOnly() == destination) {
                Log.d(TAG, "Found existing chat room")
                return room
            }
        }
        
        Log.d(TAG, "No existing room found, creating new one")
        
        // Создаём новый чат-рум
        try {
            val remoteAddress = Factory.instance().createAddress(destination)
            if (remoteAddress == null) {
                Log.e(TAG, "Failed to create address for $destination")
                return null
            }
            
            Log.d(TAG, "Created remote address: ${remoteAddress.asStringUriOnly()}")
            
            val params = core.createConferenceParams(null)
            params.isChatEnabled = true
            params.isGroupEnabled = false
            params.account = account
            val chatParams = params.chatParams ?: run {
                Log.e(TAG, "No chat params")
                return null
            }
            chatParams.ephemeralLifetime = 0
            
            val participants = arrayOf<Address>(remoteAddress)
            val chatRoom = core.createChatRoom(params, participants)
            
            Log.d(TAG, "Created new chat room: ${chatRoom?.peerAddress?.asStringUriOnly()}")
            return chatRoom
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create chat room: ${e.message}", e)
            return null
        }
    }

    /** Парсер JSON заявки — поддерживает и snake_case и camelCase */
    fun parseApplicationMessage(text: String): PromoFormState? {
        Log.i(TAG, "parseApplicationMessage: input=${text.take(200)}")
        val hasType = text.contains("\"type\":\"promo_application\"") || text.contains("\"type\": \"promo_application\"")
        Log.i(TAG, "parseApplicationMessage: has promo_application type=$hasType")
        if (!hasType) {
            Log.w(TAG, "parseApplicationMessage: NOT a promo_application type — returning null")
            return null
        }

        return try {
            val json = JSONObject(text)

            // Helper: читаем ключ в обоих форматах (snake_case и camelCase)
            fun optString(snake: String, camel: String, default: String = ""): String {
                val v = json.optString(camel, null)
                return if (v != null && v.isNotEmpty()) v else json.optString(snake, default)
            }

            fun optDouble(snake: String, camel: String, default: Double = 0.25): Double {
                val v = json.opt(camel)
                return if (v != null && v !is JSONObject && v !is JSONArray && !v.toString().equals("null", true)) v.toString().toDoubleOrNull() ?: json.optDouble(snake, default) else json.optDouble(snake, default)
            }

            fun optInt(snake: String, camel: String, default: Int = 0): Int {
                val v = json.opt(camel)
                return if (v != null && v !is JSONObject && v !is JSONArray && !v.toString().equals("null", true)) v.toString().toIntOrNull() ?: default else json.optInt(snake, default)
            }

            fun optBoolean(snake: String, camel: String, default: Boolean = false): Boolean {
                val v = json.opt(camel)
                return if (v != null && v !is JSONObject && v !is JSONArray && !v.toString().equals("null", true)) v.toString().toBoolean() else json.optBoolean(snake, default)
            }
            
            val contact = optString("contact", "contact", "")
            val country = optString("country", "country", "")
            val regionCode = optString("region_code", "region_code", "")
            val region = optString("region", "region", "")
            val cityId = optString("city_id", "city_id", "")
            val city = optString("city", "city", "")
            val postalCode = optString("postal_code", "postal_code", "")
            val from = optString("placement_from", "placement_from", "")
            val to = optString("placement_to", "placement_to", "")
            val alpha = optDouble("alpha", "alpha", 0.25).toFloat()
            val lightPortrait = optString("preview_light_portrait_url", "previewLightPortraitUrl", "")
            val lightLandscape = optString("preview_light_landscape_url", "previewLightLandscapeUrl", "")
            val lightAlpha = optDouble("preview_light_alpha", "previewLightAlpha", 0.25).toFloat()
            val lightColor = optString("preview_light_color", "previewLightColor", "#808080")
            val darkPortrait = optString("preview_dark_portrait_url", "previewDarkPortraitUrl", "")
            val darkLandscape = optString("preview_dark_landscape_url", "previewDarkLandscapeUrl", "")
            val darkAlpha = optDouble("preview_dark_alpha", "previewDarkAlpha", 0.25).toFloat()
            val darkColor = optString("preview_dark_color", "previewDarkColor", "#808080")
            val externalUrl = optString("external_url", "external_url", "")
            val emojiButtonText = optString("emoji_button_text", "emoji_button_text", "🎞️")
            val emojiSizeSp = optInt("emoji_size_sp", "emoji_size_sp", 45)
            val emojiMirrored = optBoolean("emoji_mirrored", "emoji_mirrored", false)
            val emojiHorizontalOffset = optInt("emoji_horizontal_offset", "emoji_horizontal_offset", 0)
            
            Log.i(TAG, "parseApplicationMessage: parsed contact=$contact country=$country regionCode=$regionCode region=$region cityId=$cityId city=$city")
            
            Log.i(TAG, "parseApplicationMessage: parsed contact=$contact country=$country region=$region city=$city")
            Log.i(TAG, "parseApplicationMessage: from=$from to=$to alpha=$alpha")
            Log.i(TAG, "parseApplicationMessage: lightPortrait=$lightPortrait lightLandscape=$lightLandscape")
            Log.i(TAG, "parseApplicationMessage: lightAlpha=$lightAlpha lightColor=$lightColor")
            Log.i(TAG, "parseApplicationMessage: darkPortrait=$darkPortrait darkLandscape=$darkLandscape")
            Log.i(TAG, "parseApplicationMessage: darkAlpha=$darkAlpha darkColor=$darkColor")
            Log.i(TAG, "parseApplicationMessage: externalUrl=$externalUrl emojiButtonText=$emojiButtonText emojiSizeSp=$emojiSizeSp emojiMirrored=$emojiMirrored emojiHorizontalOffset=$emojiHorizontalOffset")
            
            PromoFormState(
                contact = contact,
                country = country,
                regionCode = regionCode,
                region = region,
                cityId = cityId,
                city = city,
                postalCode = postalCode,
                from = from,
                to = to,
                alpha = alpha,
                previewLightPortraitUrl = lightPortrait,
                previewLightLandscapeUrl = lightLandscape,
                previewLightAlpha = lightAlpha,
                previewLightColor = lightColor,
                previewDarkPortraitUrl = darkPortrait,
                previewDarkLandscapeUrl = darkLandscape,
                previewDarkAlpha = darkAlpha,
                previewDarkColor = darkColor,
                externalUrl = externalUrl,
                emojiButtonText = emojiButtonText,
                emojiSizeSp = emojiSizeSp,
                emojiMirrored = emojiMirrored,
                emojiHorizontalOffset = emojiHorizontalOffset
            )
        } catch (e: Exception) {
            Log.e(TAG, "parseApplicationMessage: FAILED to parse: ${e.message}", e)
            null
        }
    }

    private fun isValidUrl(url: String): Boolean {
        return try {
            val uri = Uri.parse(url)
            // Разрешаем http и https с любым хостом
            uri.scheme?.let { it == "http" || it == "https" } == true &&
                uri.host != null &&
                uri.host!!.isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }

    // ============================================================
    // Геолокация — cascade (StateFlow)
    // ============================================================

    private fun update(block: (GeoUiState) -> GeoUiState) {
        _geoState.update(block)
    }

    private fun log(step: String) {
        Log.d("GeoCascade", step)
    }

    fun loadCountries() {
        countriesJob?.cancel()
        countriesJob = viewModelScope.launch {
            log("loadCountries: start")
            val loaded = geoManager.loadCountries().orEmpty()
            update { it.copy(countries = loaded.map { c -> GeoCountry(c.id, c.code) }) }
            log("loadCountries: loaded=${loaded.size}")
            tryContinueCascade("afterCountries")
        }
    }

    fun refreshGeo() {
        geoJob?.cancel()
        geoJob = viewModelScope.launch {
            log("refreshGeo: start")
            update { it.copy(loading = true) }
            try {
                val geo = geoManager.resolveGeo()
                val country = geo?.country
                val geoReadyVal = !country.isNullOrBlank()
                Log.d("[Promo ViewModel]", "refreshGeo: country='$country' geoReady=$geoReadyVal")
                update {
                    it.copy(
                        selectedCountryCode = country.orEmpty(),
                        selectedRegionName = geo?.region.orEmpty(),
                        selectedCityName = geo?.city.orEmpty(),
                        selectedCountryId = 0,
                        selectedRegionId = 0,
                        selectedCityId = 0,
                        regions = emptyList(),
                        cities = emptyList(),
                        geoReady = geoReadyVal
                    )
                }
                log("refreshGeo: done country=${geo?.country} geoReady=${geo?.country != null}")
                tryContinueCascade("afterGeo")
            } catch (e: Exception) {
                log("refreshGeo: error=${e.message}")
                showFormattedRedToast("Не удалось определить геопозицию", R.drawable.warning_circle)
            } finally {
                update { it.copy(loading = false) }
            }
        }
    }

    fun onCountrySelected(code: String) {
        manualCountryEvents.tryEmit(code)
    }

    fun onRegionSelected(name: String) {
        manualRegionEvents.tryEmit(name)
    }

    fun onCitySelected(name: String) {
        manualCityEvents.tryEmit(name)
    }

    private fun tryContinueCascade(reason: String) {
        val state = _geoState.value
        log("tryContinueCascade($reason): country=${state.selectedCountryCode}, region=${state.selectedRegionName}, countries=${state.countries.size}, regions=${state.regions.size}")
        val countryCode = state.selectedCountryCode.trim()
        if (countryCode.isEmpty()) { log("tryContinueCascade: empty country -> stop"); return }
        if (state.countries.isEmpty()) { log("tryContinueCascade: countries not loaded yet -> stop"); return }
        val country = state.countries.find { it.code.equals(countryCode, ignoreCase = true) }
        if (country == null) { log("tryContinueCascade: country '$countryCode' not found in list"); return }
        if (country.id != state.selectedCountryId) {
            log("tryContinueCascade: switch countryId ${state.selectedCountryId} -> ${country.id}")
            regionsJob?.cancel()
            citiesJob?.cancel()
            update { it.copy(selectedCountryId = country.id, selectedRegionId = 0, regions = emptyList(), cities = emptyList()) }
            loadRegions(country.id)
            return
        }
        continueWithRegion("sameCountry")
        continueWithCity("afterCascade")
    }

    private fun loadRegions(countryId: Int) {
        regionsJob?.cancel()
        regionsJob = viewModelScope.launch {
            log("loadRegions: countryId=$countryId")
            val loaded = geoManager.loadRegions(countryId).orEmpty()
            update { it.copy(regions = loaded.map { r -> GeoRegion(r.id, r.name) }) }
            log("loadRegions: loaded=${loaded.size}")
            continueWithRegion("afterRegions")
        }
    }

    private fun continueWithRegion(reason: String) {
        val state = _geoState.value
        val regionName = state.selectedRegionName.trim()
        log("continueWithRegion($reason): region='$regionName', regions=${state.regions.size}")
        if (regionName.isEmpty()) { log("continueWithRegion: empty region -> stop"); return }
        if (state.regions.isEmpty()) { log("continueWithRegion: regions not loaded yet -> stop"); return }
        val region = state.regions.find { it.name.equals(regionName, ignoreCase = true) }
        if (region == null) { log("continueWithRegion: region '$regionName' not found"); return }
        if (region.id == state.selectedRegionId) { log("continueWithRegion: same regionId=${region.id} -> stop"); return }
        log("continueWithRegion: switch regionId ${state.selectedRegionId} -> ${region.id}")
        citiesJob?.cancel()
        update { it.copy(selectedRegionId = region.id, cities = emptyList()) }
        loadCities(region.id)
    }

    private fun loadCities(regionId: Int) {
        citiesJob?.cancel()
        citiesJob = viewModelScope.launch {
            log("loadCities: regionId=$regionId")
            val loaded = geoManager.loadCities(regionId).orEmpty()
            val geoCities = loaded.map { c -> GeoCity(c.id, c.name) }
            update { it.copy(cities = geoCities) }
            log("loadCities: loaded=${loaded.size}")
            continueWithCity("afterCities")
        }
    }

    private fun continueWithCity(reason: String) {
        val state = _geoState.value
        val cityName = state.selectedCityName.trim()
        log("continueWithCity($reason): city='$cityName', cities=${state.cities.size}")
        if (cityName.isEmpty()) { log("continueWithCity: empty city -> stop"); return }
        if (state.cities.isEmpty()) { log("continueWithCity: cities not loaded yet -> stop"); return }
        val city = state.cities.find { it.name.equals(cityName, ignoreCase = true) }
        if (city == null) {
            // Debug: покажем все доступные имена городов для поиска
            val cityNames = state.cities.joinToString(", ") { it.name }
            log("continueWithCity: city '$cityName' NOT FOUND. Available cities: $cityNames")
            return
        }
        if (city.id == state.selectedCityId) { log("continueWithCity: same cityId=${city.id} -> stop"); return }
        log("continueWithCity: switch cityId ${state.selectedCityId} -> ${city.id}")
        update { it.copy(selectedCityId = city.id) }
    }

    // ===== Promo Stats: отдельная загрузка для каждого уровня гео =====

    /** Загрузить статистику по стране */
    fun loadStatsForCountry(countryCode: String) {
        if (countryCode.isBlank()) return
        countryStatsJob?.cancel()
        countryStatsJob = viewModelScope.launch {
            Log.i("[Promo ViewModel]", "loadStatsForCountry: start country=$countryCode")
            try {
                val result = withContext(Dispatchers.IO) {
                    AdminApiClient.getWeeklyPromoStats(countryCode = countryCode)
                }
                when (result) {
                    is AdminApiClient.Result.Ok -> {
                        Log.i("[Promo ViewModel]", "loadStatsForCountry: country=$countryCode API returned ${result.value.size} rows")
                        _countryStats.value = aggregateWeeklyStats(result.value)
                    }
                    is AdminApiClient.Result.Err -> {
                        Log.e("[Promo ViewModel]", "loadStatsForCountry: error=$countryCode ${result.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e("[Promo ViewModel]", "loadStatsForCountry: exception=$countryCode ${e.message}", e)
            }
        }
    }

    /** Загрузить статистику по региону */
    fun loadStatsForRegion(countryCode: String, regionId: Int) {
        if (countryCode.isBlank() || regionId <= 0) return
        regionStatsJob?.cancel()
        regionStatsJob = viewModelScope.launch {
            Log.i("[Promo ViewModel]", "loadStatsForRegion: start country=$countryCode region=$regionId")
            try {
                val result = withContext(Dispatchers.IO) {
                    AdminApiClient.getWeeklyPromoStats(
                        countryCode = countryCode,
                        regionCode = regionId
                    )
                }
                when (result) {
                    is AdminApiClient.Result.Ok -> {
                        Log.i("[Promo ViewModel]", "loadStatsForRegion: API returned ${result.value.size} rows")
                        _regionStats.value = aggregateWeeklyStats(result.value)
                    }
                    is AdminApiClient.Result.Err -> {
                        Log.e("[Promo ViewModel]", "loadStatsForRegion: error country=$countryCode region=$regionId ${result.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e("[Promo ViewModel]", "loadStatsForRegion: exception country=$countryCode region=$regionId ${e.message}", e)
            }
        }
    }

    /** Загрузить статистику по городу */
    fun loadStatsForCity(countryCode: String, regionId: Int, cityId: Int) {
        if (countryCode.isBlank() || regionId <= 0 || cityId <= 0) return
        cityStatsJob?.cancel()
        cityStatsJob = viewModelScope.launch {
            Log.i("[Promo ViewModel]", "loadStatsForCity: start country=$countryCode region=$regionId city=$cityId")
            try {
                val result = withContext(Dispatchers.IO) {
                    AdminApiClient.getWeeklyPromoStats(
                        countryCode = countryCode,
                        regionCode = regionId,
                        cityId = cityId
                    )
                }
                when (result) {
                    is AdminApiClient.Result.Ok -> {
                        Log.i("[Promo ViewModel]", "loadStatsForCity: API returned ${result.value.size} rows")
                        _cityStats.value = aggregateWeeklyStats(result.value)
                    }
                    is AdminApiClient.Result.Err -> {
                        Log.e("[Promo ViewModel]", "loadStatsForCity: error country=$countryCode region=$regionId city=$cityId ${result.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e("[Promo ViewModel]", "loadStatsForCity: exception country=$countryCode region=$regionId city=$cityId ${e.message}", e)
            }
        }
    }

    /** Загрузить статистику по почтовому индексу (текущий выбор + postals) */
    fun loadStatsForPostalCodes() {
        val state = _geoState.value
        val countryCode = state.selectedCountryCode
        val regionCode = state.selectedRegionId
        val cityId = state.selectedCityId
        val postalCodes = parsePostalCodes(placementPostalCode.value)
        if (postalCodes.isEmpty()) {
            _postalStats.value = null
            return
        }
        postalStatsJob?.cancel()
        postalStatsJob = viewModelScope.launch {
            Log.i("[Promo ViewModel]", "loadStatsForPostalCodes: start postals=$postalCodes")
            try {
                val result = withContext(Dispatchers.IO) {
                    AdminApiClient.getWeeklyPromoStats(
                        countryCode = if (countryCode.isNotBlank()) countryCode else null,
                        regionCode = if (regionCode > 0) regionCode else null,
                        cityId = if (cityId > 0) cityId else null,
                        postalCodes = postalCodes
                    )
                }
                when (result) {
                    is AdminApiClient.Result.Ok -> {
                        Log.i("[Promo ViewModel]", "loadStatsForPostalCodes: API returned ${result.value.size} rows")
                        _postalStats.value = aggregateWeeklyStats(result.value)
                    }
                    is AdminApiClient.Result.Err -> {
                        Log.e("[Promo ViewModel]", "loadStatsForPostalCodes: error ${result.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e("[Promo ViewModel]", "loadStatsForPostalCodes: exception ${e.message}", e)
            }
        }
    }

    /** Парсит почтовые индексы из строки (разделители: запятая, пробел, точка с запятой) */
    private fun parsePostalCodes(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(Regex("[,;\\s]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    /** Агрегировать сырые строки в недельную статистику по дням */
    private fun aggregateWeeklyStats(rows: List<AdminApiClient.PromoStatsRow>): WeeklyPromoStats {
        // Группируем по дате
        val byDate = rows.groupBy { it.statDate }

        // Получаем названия дней недели (локализованные)
        val cal = Calendar.getInstance()
        val locale = java.util.Locale.getDefault()
        val dayNames = List(7) { day ->
            cal.clear()
            cal.set(Calendar.DAY_OF_WEEK, day + 1)
            val formatter = java.text.SimpleDateFormat("EEE", locale)
            formatter.format(cal.time)
        }

        val daily = byDate.map { (date, dateRows) ->
            // Суммируем request_count за день
            val total = dateRows.sumOf { it.requestCount }

            // Парсим дату для получения названия дня
            try {
                val parts = date.split("-")
                if (parts.size == 3) {
                    cal.set(Calendar.YEAR, parts[0].toInt())
                    cal.set(Calendar.MONTH, parts[1].toInt() - 1)
                    cal.set(Calendar.DAY_OF_MONTH, parts[2].toInt())
                    val dayIndex = cal.get(Calendar.DAY_OF_WEEK) - 1
                    val dayName = if (dayIndex in dayNames.indices) dayNames[dayIndex] else ""
                    DailyPromoStats(date, dayName, total)
                } else {
                    DailyPromoStats(date, "", total)
                }
            } catch (e: Exception) {
                DailyPromoStats(date, "", total)
            }
        }.sortedBy { it.date }

        val totalRequests = daily.sumOf { it.requestCount }
        val avgPerDay = if (daily.isNotEmpty()) totalRequests.toDouble() / daily.size else 0.0

        return WeeklyPromoStats(daily, totalRequests, avgPerDay)
    }

    /** Сформировать читаемую строку статистики для отображения */
    fun formatStatsText(stats: WeeklyPromoStats?, noDataText: String): String {
        if (stats == null || stats.daily.isEmpty()) return noDataText

        val dailyStr = stats.daily.joinToString(", ") { "${it.dayName}: ${it.requestCount}" }
        return "$dailyStr | Итого: ${stats.totalRequests} | Ср/день: ${"%.1f".format(stats.avgPerDay)}"
    }

    /** Есть ли почтовые индексы для отображения кнопки refresh stats */
    fun hasPostalCodes(): Boolean {
        return placementPostalCode.value?.let {
            it.split(Regex("[,;\\s]+")).any { pc -> pc.trim().isNotEmpty() }
        } ?: false
    }

    private fun handleCountrySelected(code: String) {
        if (code.isBlank() || code == "-") return
        val state = _geoState.value
        if (code == state.selectedCountryCode) return
        val country = state.countries.find {
            it.code == code
        } ?: run { log("handleCountrySelected: '$code' not found"); return }
        log("handleCountrySelected: $code (id=${country.id})")
        regionsJob?.cancel()
        citiesJob?.cancel()
        update {
            it.copy(
                selectedCountryCode = code, selectedRegionName = "", selectedCityName = "",
                selectedCountryId = country.id, selectedRegionId = 0,
                regions = emptyList(), cities = emptyList(),
                geoReady = true
            )
        }
        loadRegions(country.id)
    }

    private fun handleRegionSelected(name: String) {
        if (name.isBlank() || name == "-") return
        val state = _geoState.value
        if (name == state.selectedRegionName) return
        val region = state.regions.find { it.name == name } ?: run { log("handleRegionSelected: '$name' not found"); return }
        log("handleRegionSelected: $name (id=${region.id})")
        citiesJob?.cancel()
        update {
            it.copy(selectedRegionName = name, selectedCityName = "", selectedCityId = 0, selectedRegionId = region.id, cities = emptyList())
        }
        loadCities(region.id)
    }

    private fun handleCitySelected(name: String) {
        if (name.isBlank() || name == "-") return
        val state = _geoState.value
        if (name == state.selectedCityName) return
        val city = state.cities.find { it.name == name }
        log("handleCitySelected: $name (id=${city?.id})")
        update { it.copy(selectedCityName = name, selectedCityId = city?.id ?: 0) }
    }

    /** Обновить alpha размещения */
    fun onPlacementAlphaChanged(alpha: Float) {
        placementAlpha.value = alpha
        val coreContext = org.linphone.LinphoneApplication.Companion.coreContext
        val prefs = coreContext.context.getSharedPreferences(PREFS_NAME, 0)
        prefs.edit().putFloat(KEY_PLACEMENT_ALPHA, alpha).apply()
    }

    /** Обновить alpha превью — Light */
    fun onPreviewLightAlphaChanged(alpha: Float) {
        previewLightAlpha.value = alpha
    }

    /** Обновить alpha превью — Dark */
    fun onPreviewDarkAlphaChanged(alpha: Float) {
        previewDarkAlpha.value = alpha
    }

    /** Обновить цвет канваса — Light */
    fun onPreviewLightColorChanged(color: String) {
        previewLightColor.value = color
    }

    /** Обновить цвет канваса — Dark */
    fun onPreviewDarkColorChanged(color: String) {
        previewDarkColor.value = color
    }

    /** Обновить внешний URL для рекламного баннера */
    fun onExternalUrlChanged(url: String) {
        externalUrl.value = url
        val coreContext = org.linphone.LinphoneApplication.Companion.coreContext
        val prefs = coreContext.context.getSharedPreferences(PREFS_NAME, 0)
        if (url.isNotEmpty()) {
            prefs.edit().putString(KEY_EXTERNAL_URL, url).apply()
        } else {
            prefs.edit().remove(KEY_EXTERNAL_URL).apply()
        }
    }

    /** Сохранить настройки кнопки рекламы */
    private fun saveButtonSettings() {
        val coreContext = org.linphone.LinphoneApplication.Companion.coreContext
        val prefs = coreContext.context.getSharedPreferences(PREFS_NAME, 0)
        prefs.edit()
            .putString(KEY_EMOJI_BUTTON_TEXT, emojiButtonText.value)
            .putInt(KEY_EMOJI_SIZE_SP, emojiSizeSp.value ?: 45)
            .putBoolean(KEY_EMOJI_MIRRORED, emojiMirrored.value ?: false)
            .putInt(KEY_EMOJI_HORIZONTAL_OFFSET, emojiHorizontalOffset.value ?: 0)
            .apply()
    }

    /** Обновить эмодзи кнопки */
    fun onEmojiButtonTextChanged(text: String) {
        emojiButtonText.value = text.ifEmpty { "🎞️" }
        saveButtonSettings()
    }

    /** Обновить размер эмодзи */
    fun onEmojiSizeSpChanged(size: Int) {
        emojiSizeSp.value = size
        saveButtonSettings()
    }

    /** Обновить отражение эмодзи */
    fun onEmojiMirroredChanged(mirrored: Boolean) {
        emojiMirrored.value = mirrored
        saveButtonSettings()
    }

    /** Обновить горизонтальное смещение эмодзи */
    fun onEmojiHorizontalOffsetChanged(offset: Int) {
        emojiHorizontalOffset.value = offset
        saveButtonSettings()
    }

    // ============================================================
    // Promo tracking: параллельная загрузка JSON + отправка статистики
    // ============================================================

    /**
     * Загрузить промо-JSON и отправить трекинг-запрос параллельно и независимо.
     *
     * loadPromoJson — может провалиться, это не влияет на sendPromoRequest.
     * sendPromoRequest — срабатывает всегда, даже если JSON-загрузка не удалась.
     * Ошибки только логируются, UI не блокируется.
     */
    fun loadPromoAndTrackStats() {
        val state = _geoState.value
        val countryCode = state.selectedCountryCode.trim()
        val regionId = state.selectedRegionId
        val regionName = state.selectedRegionName
        val cityName = state.selectedCityName.trim()
        val cityId = state.cities.find { it.name == cityName }?.id ?: 0
        val postalCode = placementPostalCode.value?.takeIf { it.isNotBlank() }

        if (countryCode.isEmpty()) {
            Log.d(TAG, "loadPromoAndTrackStats: skipped — country not resolved yet")
            return
        }

        Log.d(TAG, "loadPromoAndTrackStats: country=$countryCode regionId=$regionId regionName=$regionName city=$cityName($cityId) postal=$postalCode")

        // Независимая загрузка промо-JSON (каскад: postal > city > region > country > WORLD)
        viewModelScope.launch {
            try {
                PromoJsonLoader.loadPromoJson(countryCode, regionId, cityId.toString(), postalCode)
            } catch (e: Exception) {
                Log.w(TAG, "Promo JSON load failed: ${e.message}", e)
            }
        }

        // Независимая отправка трекинг-запроса на xmobile-admin
        viewModelScope.launch {
            try {
                AdminApiClient.sendPromoRequest(
                    geoEndpoint,
                    countryCode,
                    regionId,
                    regionName,
                    cityId,
                    cityName,
                    postalCode,
                    geoEndpoint.trimBase()
                )
            } catch (e: Exception) {
                Log.w(TAG, "Promo request send failed: ${e.message}", e)
            }
        }
    }
}

data class PromoFormState(
    // Section 1: Размещение рекламы
    val contact: String,
    val country: String,
    val regionCode: String,
    val region: String,
    val cityId: String,
    val city: String,
    val postalCode: String,
    val from: String,
    val to: String,
    val alpha: Float,
    // Section 2: Light превью
    val previewLightPortraitUrl: String,
    val previewLightLandscapeUrl: String,
    val previewLightAlpha: Float,
    val previewLightColor: String,
    // Section 3: Dark превью
    val previewDarkPortraitUrl: String,
    val previewDarkLandscapeUrl: String,
    val previewDarkAlpha: Float,
    val previewDarkColor: String,
    // Section 4: External URL
    val externalUrl: String,
    // Section 5: Кнопка открытия рекламы
    val emojiButtonText: String,
    val emojiSizeSp: Int,
    val emojiMirrored: Boolean,
    val emojiHorizontalOffset: Int
)
