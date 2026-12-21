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
package org.linphone.ui.main.promo.fragment

import android.app.DatePickerDialog
import android.app.Dialog
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.DatePicker
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.findNavController
import android.util.Log
import coil3.dispose
import coil3.load
import coil3.request.CachePolicy
import coil3.request.crossfade
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import org.linphone.R
import org.linphone.ui.main.fragment.GenericMainFragment
import org.linphone.ui.main.promo.viewmodel.PromoViewModel
import org.linphone.databinding.PromoFragmentBinding

class PromoFragment : GenericMainFragment() {

    private lateinit var binding: PromoFragmentBinding
    private lateinit var viewModel: PromoViewModel
    private lateinit var lightAlphaSpinner: Spinner
    private lateinit var darkAlphaSpinner: Spinner
    private lateinit var previewImage: ImageView

    private val alphaValues = arrayOf("25%", "35%", "45%", "55%", "65%", "75%", "85%")
    private val alphaMap =
        mapOf("25%" to 0.25f, "35%" to 0.35f, "45%" to 0.45f, "55%" to 0.55f, "65%" to 0.65f, "75%" to 0.75f, "85%" to 0.85f)

    /** Найти индекс по значению alpha */
    private fun alphaIndex(alpha: Float?): Int {
        return alphaMap.entries.indexOfFirst { it.value == alpha }.takeIf { it >= 0 } ?: 0
    }

    override fun onCreateView(
        inflater: android.view.LayoutInflater,
        container: android.view.ViewGroup?,
        savedInstanceState: Bundle?
    ): android.view.View {
        binding = PromoFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.lifecycleOwner = viewLifecycleOwner
        viewModel = ViewModelProvider(this)[PromoViewModel::class.java]
        (viewModel as PromoViewModel).setSharedViewModel(sharedViewModel)
        binding.viewModel = viewModel

        observeToastEvents(viewModel)

        // Проверка pending promo JSON из ConversationFragment
        checkPendingPromoJson()

        // Наблюдение за входящей заявкой
        viewModel.incomingApplicationEvent.observe(viewLifecycleOwner) { event ->
            event?.consume { formState ->
                showIncomingApplicationDialog(formState)
            }
        }

        // Проверка pending promo JSON из ConversationFragment
        checkPendingPromoJson()

        // Запуск «Новая беседа» при нажатии «Поделиться»
        viewModel.startConversationEvent.observe(viewLifecycleOwner) { event ->
            event?.consume {
                // Country/region/city — читаем из geoState (как в submitApplication)
                val geoState = viewModel.geoState.value
                val country = geoState.selectedCountryCode
                val regionCode = geoState.selectedRegionId.toString()
                val regionName = geoState.selectedRegionName
                val cityId = geoState.selectedCityId.toString()
                val cityName = geoState.selectedCityName
                
                // Подготовить JSON для добавления в поле ввода чата
                val json = viewModel.buildApplicationMessage(
                    viewModel.placementContact.value ?: "",
                    country,
                    regionCode, regionName,
                    cityId, cityName,
                    viewModel.placementPostalCode.value ?: "",
                    viewModel.placementFrom.value ?: "",
                    viewModel.placementTo.value ?: "",
                    viewModel.placementAlpha.value ?: 0.25f,
                    viewModel.previewLightPortraitUrl.value ?: "",
                    viewModel.previewLightLandscapeUrl.value ?: "",
                    viewModel.previewLightAlpha.value ?: 0.25f,
                    viewModel.previewLightColor.value ?: "#808080",
                    viewModel.previewDarkPortraitUrl.value ?: "",
                    viewModel.previewDarkLandscapeUrl.value ?: "",
                    viewModel.previewDarkAlpha.value ?: 0.25f,
                    viewModel.previewDarkColor.value ?: "#808080",
                    viewModel.externalUrl.value ?: "",
                    viewModel.emojiButtonText.value ?: "🎞️",
                    viewModel.emojiSizeSp.value ?: 45,
                    viewModel.emojiMirrored.value ?: false,
                    viewModel.emojiHorizontalOffset.value ?: 0
                )
                Log.i("PromoFragment", "shareInChat: country=$country regionCode=$regionCode regionName=$regionName cityId=$cityId cityName=$cityName json=${json.take(200)}")
                // Установить JSON в sharedViewModel
                sharedViewModel.pendingPromoJson = json

            requireView().findNavController().navigate(R.id.action_promoFragment_to_startConversationFragment)
            }
        }

        // При возвращении из StartConversationFragment — автоматически закрыть PromoFragment
        // (handled by StartConversationFragment's promo context check)

        binding.setBackClickListener { goBack() }
        binding.setApplyPreviewClickListener { v ->
            // Установить приоритет ручных картинок (session-only)
            org.solplatform.solsip.promo.ui.PromoBannerView.setManualPriority(true)
            viewModel.applyPreview(v)
        }

        // Кнопки — через setOnClickListener напрямую
        binding.root.findViewById<View>(R.id.submit_app_button)?.setOnClickListener {
            viewModel.submitApplication()
        }
        binding.root.findViewById<View>(R.id.share_app_button)?.setOnClickListener {
            viewModel.shareInChat()
        }
        binding.root.findViewById<View>(R.id.ads_share_app_button)?.setOnClickListener {
            viewModel.shareInChat()
        }

        // Кнопка обновления геопозиции
        binding.root.findViewById<View>(R.id.refresh_geo_button)?.setOnClickListener {
            viewModel.refreshGeo()
        }

        // Сбросить маркер "скрыть на 24 часа" при открытии настроек Реклама
        val prefs = requireContext().getSharedPreferences("promo_prefs", 0)
        if (prefs.getLong("ad_hide_until", 0L) > 0) {
            prefs.edit().remove("ad_hide_until").apply()
        }

        // --- AI Prompt секция ---
        val aiPromptCopyButton = binding.root.findViewById<TextView>(R.id.ai_prompt_copy_button)
        val aiPromptText = binding.root.findViewById<TextView>(R.id.ai_prompt_text)
        val aiPromptUrlInput = binding.root.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.ai_prompt_url_input)
        val aiPromptOpenGrokButton = binding.root.findViewById<TextView>(R.id.ai_prompt_open_grok_button)

        // Функция: собрать промт из шаблона + URL
        fun buildPromptText(): String {
            val template = resources.getString(R.string.promo_ai_prompt_template)
            val url = aiPromptUrlInput?.text?.toString()?.trim() ?: ""
            return if (url.isNotBlank()) {
                template.replace("[YOUR AD IMAGE URL]", url)
                    .replace("[ВАША ССЫЛКА НА КАРТИНКУ]", url)
            } else {
                template
            }
        }
        
        // Загружаем URL из prefs или промт из шаблона
        val savedUrl = prefs.getString("ai_prompt_url", null)
        aiPromptUrlInput?.setText(savedUrl)
        aiPromptText?.text = buildPromptText()
        
        // При изменении URL — автоматически обновляем промт
        aiPromptUrlInput?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: android.text.Editable?) {
                aiPromptText?.text = buildPromptText()
                prefs.edit().putString("ai_prompt_url", s?.toString()?.trim()).apply()
            }
        })
        
        aiPromptCopyButton?.setOnClickListener {
            val prompt = aiPromptText?.text?.toString() ?: buildPromptText()
            
            // Копируем в буфер обмена
            val clipboard = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("ai_prompt", prompt)
            clipboard.setPrimaryClip(clip)
            
            // Показываем тост
            android.widget.Toast.makeText(requireContext(), R.string.promo_ai_prompt_copied, android.widget.Toast.LENGTH_SHORT).show()
        }
        
        aiPromptOpenGrokButton?.setOnClickListener {
            val grokPackage = "com.xai"
            val grokIntent = requireContext().packageManager.getLaunchIntentForPackage(grokPackage)
            
            if (grokIntent != null) {
                startActivity(grokIntent)
            } else {
                val webIntent = android.content.Intent(
                    android.content.Intent.ACTION_VIEW, 
                    android.net.Uri.parse("https://grok.com")
                )
                startActivity(webIntent)
            }
        }

        // Views from included layouts — access via findViewById
        lightAlphaSpinner = binding.root.findViewById(R.id.light_alpha_spinner)
        darkAlphaSpinner = binding.root.findViewById(R.id.dark_alpha_spinner)
        previewImage = binding.root.findViewById(R.id.preview_image)

        // --- Геолокация: Spinners для страны/региона/города ---
        setupGeoSpinners()

        // --- Календарь для полей From/To ---
        val fromTextView = binding.root.findViewById<TextView>(R.id.placement_from)
        val toTextView = binding.root.findViewById<TextView>(R.id.placement_to)
        setupDatePicker(fromTextView, true)
        setupDatePicker(toTextView, false)
        
        // Обновлять TextView text при изменении значений из viewModel
        // Используем post {} чтобы сработать даже если значение уже установлено ДО подписки
        viewModel.placementFrom.observe(viewLifecycleOwner) { value ->
            fromTextView?.text = value ?: ""
        }
        viewModel.placementTo.observe(viewLifecycleOwner) { value ->
            toTextView?.text = value ?: ""
        }
        // Принудительно обновить UI если значение уже есть (checkPendingPromoJson заполнил LiveData до подписки)
        fromTextView?.text = viewModel.placementFrom.value ?: ""
        toTextView?.text = viewModel.placementTo.value ?: ""

        // Обновлять статистику при изменении почтового индекса
        val postalCodeEditText = binding.root.findViewById<androidx.appcompat.widget.AppCompatEditText>(R.id.placement_postal_code)
        postalCodeEditText?.addTextChangedListener(object : android.text.TextWatcher {
            private var isUpdating = false

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: android.text.Editable?) {
                if (isUpdating) return
                isUpdating = true
                viewModel.placementPostalCode.value = s?.toString() ?: ""
                // Дебаунс: ждём 500ms после окончания ввода
                viewLifecycleOwner.lifecycleScope.launch {
                    kotlinx.coroutines.delay(500)
                    viewModel.loadStatsForPostalCodes()
                    isUpdating = false
                }
            }
        })

        // Инициализировать геопозицию (через сервер xmobile-admin, без разрешений)
        viewModel.refreshGeo()
        
        // Загрузить список стран для dropdown (каскадная загрузка)
        viewModel.loadCountries()

        // Color picker — Light
        val lightColorHex = binding.root.findViewById<TextView>(R.id.light_color_hex)
        val lightColorPreview = binding.root.findViewById<View>(R.id.light_color_preview)

        fun updateLightColor(color: String) {
            lightColorHex.doOnLayout {
                // color is like "#808080", store only the 6 hex digits
                lightColorHex.setText(color.substring(1))
            }
            try {
                lightColorPreview.setBackgroundColor(Color.parseColor(color))
            } catch (e: Exception) {
                lightColorPreview.setBackgroundColor(Color.GRAY)
            }
        }
        updateLightColor(viewModel.previewLightColor.value ?: "#808080")

        // Normalize and apply color on focus lost
        lightColorHex.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                var hex = lightColorHex.text.toString().trim().uppercase()
                if (hex.isEmpty()) hex = "808080"
                if (hex.length == 6 && hex.matches(Regex("[0-9A-F]{6}"))) {
                    val fullColor = "#$hex"
                    lightColorHex.setText(hex)
                    viewModel.onPreviewLightColorChanged(fullColor)
                }
            }
        }

        // Color picker — Dark
        val darkColorHex = binding.root.findViewById<TextView>(R.id.dark_color_hex)
        val darkColorPreview = binding.root.findViewById<View>(R.id.dark_color_preview)

        fun updateDarkColor(color: String) {
            darkColorHex.doOnLayout {
                darkColorHex.setText(color.substring(1))
            }
            try {
                darkColorPreview.setBackgroundColor(Color.parseColor(color))
            } catch (e: Exception) {
                darkColorPreview.setBackgroundColor(Color.GRAY)
            }
        }
        updateDarkColor(viewModel.previewDarkColor.value ?: "#808080")

        // Normalize and apply color on focus lost
        darkColorHex.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                var hex = darkColorHex.text.toString().trim().uppercase()
                if (hex.isEmpty()) hex = "808080"
                if (hex.length == 6 && hex.matches(Regex("[0-9A-F]{6}"))) {
                    val fullColor = "#$hex"
                    darkColorHex.setText(hex)
                    viewModel.onPreviewDarkColorChanged(fullColor)
                }
            }
        }

        // Spinner adapter
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, alphaValues)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        // Spinner: alpha preview — Light
        lightAlphaSpinner.adapter = adapter
        lightAlphaSpinner.setSelection(alphaIndex(viewModel.previewLightAlpha.value))

        lightAlphaSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val key = parent?.getItemAtPosition(position).toString()
                viewModel.onPreviewLightAlphaChanged(alphaMap[key] ?: 0.25f)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Spinner: alpha preview — Dark
        darkAlphaSpinner.adapter = adapter
        darkAlphaSpinner.setSelection(alphaIndex(viewModel.previewDarkAlpha.value))

        darkAlphaSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val key = parent?.getItemAtPosition(position).toString()
                viewModel.onPreviewDarkAlphaChanged(alphaMap[key] ?: 0.25f)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Наблюдение за alpha — обновляем позицию спиннера
        viewModel.previewLightAlpha.observe(viewLifecycleOwner) {
            lightAlphaSpinner.setSelection(alphaIndex(it))
        }
        viewModel.previewDarkAlpha.observe(viewLifecycleOwner) {
            darkAlphaSpinner.setSelection(alphaIndex(it))
        }

        // Custom color button — Light
        binding.root.findViewById<View>(R.id.light_custom_color_button)?.setOnClickListener {
            val currentHex = viewModel.previewLightColor.value ?: "#808080"
            showColorPickerDialog(currentHex) { color ->
                viewModel.onPreviewLightColorChanged(color)
                updateLightColor(color)
            }
        }

        // Custom color button — Dark
        binding.root.findViewById<View>(R.id.dark_custom_color_button)?.setOnClickListener {
            val currentHex = viewModel.previewDarkColor.value ?: "#808080"
            showColorPickerDialog(currentHex) { color ->
                viewModel.onPreviewDarkColorChanged(color)
                updateDarkColor(color)
            }
        }

        // Наблюдение за цветом — обновляем HEX и preview
        viewModel.previewLightColor.observe(viewLifecycleOwner) { color ->
            updateLightColor(color)
        }
        viewModel.previewDarkColor.observe(viewLifecycleOwner) { color ->
            updateDarkColor(color)
        }

        // --- Настройки кнопки рекламы ---
        val emojiEditText = binding.root.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.emoji_edit_text)
        val emojiOffsetSlider = binding.root.findViewById<com.google.android.material.slider.Slider>(R.id.emoji_offset_slider)
        val offsetValueText = binding.root.findViewById<TextView>(R.id.offset_value_text)
        val emojiSizeSlider = binding.root.findViewById<com.google.android.material.slider.Slider>(R.id.emoji_size_slider)
        val emojiSizeValueText = binding.root.findViewById<TextView>(R.id.emoji_size_value_text)
        val buttonPreviewText = binding.root.findViewById<TextView>(R.id.button_preview_text)
        
        // Читаем из prefs сразу (LiveData может быть ещё не загружено)
        val rawEmoji = prefs.getString("emoji_button_text", "") ?: ""
        val savedEmoji = rawEmoji.takeIf { it.isNotEmpty() } ?: "🎞️"
        val savedOffset = prefs.getInt("emoji_horizontal_offset", 0)
        val savedSize = prefs.getInt("emoji_size_sp", 26)
        val savedMirrored = prefs.getBoolean("emoji_mirrored", false)
        
        // Настройки Slider смещения — из-за bug с XML-атрибутами задаём программно
        emojiOffsetSlider?.run {
            valueFrom = -50f
            valueTo = 50f
            value = savedOffset.toFloat()
        }
        offsetValueText?.text = "$savedOffset dp"
        
        // Настройки Slider размера эмодзи — из-за bug с XML-атрибутами задаём программно
        emojiSizeSlider?.run {
            valueFrom = 12f
            valueTo = 96f
            value = savedSize.toFloat()
        }
        emojiSizeValueText?.text = "$savedSize sp"

        emojiEditText?.setText(savedEmoji)
        emojiEditText?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: android.text.Editable?) {
                viewModel.onEmojiButtonTextChanged(s.toString())
            }
        })

        emojiOffsetSlider?.addOnChangeListener { slider, value, fromUser ->
            val offset = value.toInt()
            viewModel.onEmojiHorizontalOffsetChanged(offset)
            offsetValueText?.text = "$offset dp"
        }
        
        emojiSizeSlider?.addOnChangeListener { slider, value, fromUser ->
            val size = value.toInt()
            viewModel.onEmojiSizeSpChanged(size)
            emojiSizeValueText?.text = "$size sp"
            buttonPreviewText?.textSize = size.toFloat()
        }

        // Обновляем превью при изменении эмодзи
        viewModel.emojiButtonText.observe(viewLifecycleOwner) { emoji ->
            buttonPreviewText?.text = emoji
        }

        viewModel.emojiSizeSp.observe(viewLifecycleOwner) { size ->
            buttonPreviewText?.textSize = size.toFloat()
        }

        // Отражение эмодзи
        val emojiMirrorSwitch = binding.root.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.emoji_mirror_switch)
        emojiMirrorSwitch?.isChecked = savedMirrored
        emojiMirrorSwitch?.setOnCheckedChangeListener { _, isChecked ->
            viewModel.onEmojiMirroredChanged(isChecked)
        }

        // Наблюдение за URL превью
        viewModel.previewImageUrl.observe(viewLifecycleOwner) { url ->
            if (!url.isNullOrEmpty()) {
                // Cache-busting: добавляем timestamp чтобы сервер не отдавал кэш
                val cacheBustUrl = if (url.contains("?")) "$url&_cb=${System.currentTimeMillis()}" else "$url?_cb=${System.currentTimeMillis()}"
                previewImage.load(cacheBustUrl) {
                    memoryCachePolicy(CachePolicy.DISABLED)
                    diskCachePolicy(CachePolicy.DISABLED)
                    crossfade(true)
                    listener(
                        onError = { _, _ ->
                            previewImage.visibility = View.GONE
                        },
                        onSuccess = { _, result ->
                            previewImage.visibility = View.VISIBLE
                        }
                    )
                }
            } else {
                previewImage.visibility = View.GONE
            }
        }
        
        // Наблюдение за previewLightPortraitUrl — обновлять preview image если URL уже установлен
        viewModel.previewLightPortraitUrl.observe(viewLifecycleOwner) { url ->
            if (!url.isNullOrEmpty()) {
                val cacheBustUrl = if (url.contains("?")) "$url&_cb=${System.currentTimeMillis()}" else "$url?_cb=${System.currentTimeMillis()}"
                previewImage.load(cacheBustUrl) {
                    memoryCachePolicy(CachePolicy.DISABLED)
                    diskCachePolicy(CachePolicy.DISABLED)
                    crossfade(true)
                    listener(
                        onError = { _, _ ->
                            previewImage.visibility = View.GONE
                        },
                        onSuccess = { _, _ ->
                            previewImage.visibility = View.VISIBLE
                        }
                    )
                }
            } else {
                previewImage.visibility = View.GONE
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        previewImage.dispose()
    }

    // ============================================================
    // Геолокация: Spinners
    // ============================================================

    /**
     * Настроить Spinners для страны, региона и города.
     *
     * Fragment ТОЛЬКО отображает списки и selection.
     * Каскад управляется полностью во ViewModel.
     */
    private fun setupGeoSpinners() {
        val countrySpinner = binding.root.findViewById<Spinner>(R.id.placement_country_spinner)
        val regionSpinner = binding.root.findViewById<Spinner>(R.id.placement_region_spinner)
        val citySpinner = binding.root.findViewById<Spinner>(R.id.placement_city_spinner)

        val countryNames = mutableListOf<String>()
        val regionNames = mutableListOf<String>()
        val cityNames = mutableListOf<String>()

        val countryAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, countryNames)
        val regionAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, regionNames)
        val cityAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, cityNames)

        countryAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        regionAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        cityAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        countrySpinner.adapter = countryAdapter
        regionSpinner.adapter = regionAdapter
        citySpinner.adapter = cityAdapter

        // Подписка на StateFlow
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.geoState.collect { state ->
                    if (state.loading) {
                        countryNames.clear(); countryNames.add("-"); countryAdapter.notifyDataSetChanged()
                        regionNames.clear(); regionNames.add("-"); regionAdapter.notifyDataSetChanged()
                        cityNames.clear(); cityNames.add("-"); cityAdapter.notifyDataSetChanged()
                        return@collect
                    }

                    countryNames.clear()
                    if (state.countries.isNotEmpty()) {
                        countryNames.addAll(state.countries.map { it.code })
                    } else {
                        countryNames.add("-")
                    }
                    countryAdapter.notifyDataSetChanged()
                    val cp = countryNames.indexOfFirst { it.equals(state.selectedCountryCode, ignoreCase = true) }
                    if (cp >= 0) countrySpinner.setSelection(cp, false)

                    regionNames.clear()
                    if (state.regions.isNotEmpty()) {
                        regionNames.addAll(state.regions.map { it.name })
                    } else {
                        regionNames.add("-")
                    }
                    regionAdapter.notifyDataSetChanged()
                    val rp = regionNames.indexOfFirst { it.equals(state.selectedRegionName, ignoreCase = true) }
                    if (rp >= 0) {
                        regionSpinner.setSelection(rp, false)
                    } else if (regionNames.isNotEmpty()) regionSpinner.setSelection(0, false)

                    cityNames.clear()
                    if (state.cities.isNotEmpty()) {
                        cityNames.addAll(state.cities.map { it.name })
                    } else {
                        cityNames.add("-")
                    }
                    cityAdapter.notifyDataSetChanged()
                    val cip = cityNames.indexOfFirst { it.equals(state.selectedCityName, ignoreCase = true) }
                    if (cip >= 0) {
                        citySpinner.setSelection(cip, false)
                    } else if (cityNames.isNotEmpty()) citySpinner.setSelection(0, false)
                }
            }
        }

        countrySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = parent?.getItemAtPosition(position)?.toString().orEmpty()
                if (selected.isEmpty() || selected == "-") return
                if (selected == viewModel.geoState.value.selectedCountryCode) return
                Log.i("[Promo Fragment]", "country selected: $selected")
                viewModel.onCountrySelected(selected)
                viewModel.loadStatsForCountry(selected)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        regionSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = parent?.getItemAtPosition(position)?.toString().orEmpty()
                if (selected.isEmpty() || selected == "-") return
                if (selected == viewModel.geoState.value.selectedRegionName) return
                Log.i("[Promo Fragment]", "region selected: $selected")
                viewModel.onRegionSelected(selected)
                // Stats для региона — после того как regionId обновился
                viewLifecycleOwner.lifecycleScope.launch {
                    viewModel.geoState.collect { state ->
                        if (state.selectedRegionName == selected && state.selectedRegionId > 0) {
                            viewModel.loadStatsForRegion(
                                state.selectedCountryCode,
                                state.selectedRegionId
                            )
                            return@collect
                        }
                    }
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        citySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = parent?.getItemAtPosition(position)?.toString().orEmpty()
                if (selected.isEmpty() || selected == "-") return
                if (selected == viewModel.geoState.value.selectedCityName) return
                Log.i("[Promo Fragment]", "city selected: $selected")
                viewModel.onCitySelected(selected)
                // Stats для города — после того как cityId обновился
                viewLifecycleOwner.lifecycleScope.launch {
                    viewModel.geoState.collect { state ->
                        if (state.selectedCityName == selected && state.selectedCityId > 0) {
                            viewModel.loadStatsForCity(
                                state.selectedCountryCode,
                                state.selectedRegionId,
                                state.selectedCityId
                            )
                            return@collect
                        }
                    }
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Stats TextViews
        val statsCountry = binding.root.findViewById<TextView>(R.id.stats_country)
        val statsRegion = binding.root.findViewById<TextView>(R.id.stats_region)
        val statsCity = binding.root.findViewById<TextView>(R.id.stats_city)
        val statsPostal = binding.root.findViewById<TextView>(R.id.stats_postal_code)
        val refreshStatsButton = binding.root.findViewById<TextView>(R.id.refresh_stats_button)
        val noDataText = resources.getString(R.string.promo_stats_no_data)

        // Подписка на country stats
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.countryStats.collect { stats ->
                    val text = viewModel.formatStatsText(stats, noDataText)
                    Log.i("[Promo Fragment]", "countryStats updated: text='$text'")
                    statsCountry.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
                    statsCountry.text = text
                }
            }
        }

        // Подписка на region stats
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.regionStats.collect { stats ->
                    val text = viewModel.formatStatsText(stats, noDataText)
                    Log.i("[Promo Fragment]", "regionStats updated: text='$text'")
                    statsRegion.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
                    statsRegion.text = text
                }
            }
        }

        // Подписка на city stats
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.cityStats.collect { stats ->
                    val text = viewModel.formatStatsText(stats, noDataText)
                    Log.i("[Promo Fragment]", "cityStats updated: text='$text'")
                    statsCity.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
                    statsCity.text = text
                }
            }
        }

        // Подписка на postal stats
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.postalStats.collect { stats ->
                    val text = viewModel.formatStatsText(stats, noDataText)
                    val hasPostalCodes = viewModel.hasPostalCodes()
                    Log.i("[Promo Fragment]", "postalStats updated: text='$text' hasPostalCodes=$hasPostalCodes")
                    statsPostal.visibility = if (text.isNotEmpty() && hasPostalCodes) View.VISIBLE else View.GONE
                    refreshStatsButton.visibility = if (hasPostalCodes) View.VISIBLE else View.GONE
                    if (text.isNotEmpty()) {
                        statsPostal.text = text
                    }
                }
            }
        }

        // Кнопка обновления статистики
        refreshStatsButton.setOnClickListener {
            Log.i("[Promo Fragment]", "refresh stats button clicked")
            viewModel.loadStatsForPostalCodes()
        }

        // Загрузить stats ОДИН РАЗ когда geoReady=true (первое срабатывание) — только country
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.geoState
                    .filter { it.geoReady }
                    .take(1)
                    .collect { state ->
                        Log.i("[Promo Fragment]", "geoReady=true (first), loading country stats: country=${state.selectedCountryCode}")
                        val code = state.selectedCountryCode
                        viewModel.loadStatsForCountry(code)
                    }
            }
        }

        // Загрузить region stats когда regionId > 0
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.geoState
                    .filter { it.selectedRegionId > 0 }
                    .take(1)
                    .collect { state ->
                        Log.i("[Promo Fragment]", "regionId=${state.selectedRegionId}, loading region stats")
                        viewModel.loadStatsForRegion(state.selectedCountryCode, state.selectedRegionId)
                    }
            }
        }

        // Загрузить city stats когда cityId > 0
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.geoState
                    .filter { it.selectedCityId > 0 }
                    .take(1)
                    .collect { state ->
                        Log.i("[Promo Fragment]", "cityId=${state.selectedCityId}, loading city stats")
                        viewModel.loadStatsForCity(state.selectedCountryCode, state.selectedRegionId, state.selectedCityId)
                    }
            }
        }
    }

    /** Настроить DatePickerDialog для TextView (from/to поля) */
    private fun setupDatePicker(textView: TextView?, isFromField: Boolean) {
        textView?.setOnClickListener {
            val calendar = Calendar.getInstance()
            val year = calendar.get(Calendar.YEAR)
            val month = calendar.get(Calendar.MONTH)
            val day = calendar.get(Calendar.DAY_OF_MONTH)

            val datePickerDialog = DatePickerDialog(
                requireContext(),
                { _: DatePicker, selectedYear: Int, selectedMonth: Int, selectedDay: Int ->
                    // Форматируем дату в yyyy-MM-dd (ISO 8601)
                    val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                    val formattedDate = dateFormat.format(
                        Calendar.Builder()
                        .setDate(selectedYear, selectedMonth, selectedDay)
                        .build().time
                    )

                    if (isFromField) {
                        viewModel.placementFrom.value = formattedDate
                    } else {
                        viewModel.placementTo.value = formattedDate
                    }
                },
                year, month, day
            )
            datePickerDialog.show()
        }
    }

    /** Проверить pending promo JSON из ConversationFragment */
    private fun checkPendingPromoJson() {
        val json = sharedViewModel.pendingPromoJson
        Log.i("PromoFragment", "checkPendingPromoJson: pendingPromoJson=${json?.take(200) ?: "null"}")
        if (json.isNullOrEmpty()) {
            Log.w("PromoFragment", "checkPendingPromoJson: JSON is empty or null — skipping")
            return
        }

        // Парсить JSON через ViewModel
        val formState = viewModel.parseApplicationMessage(json)
        Log.i("PromoFragment", "checkPendingPromoJson: parseApplicationMessage returned=${formState != null}")
        if (formState != null) {
            Log.i("PromoFragment", "checkPendingPromoJson: formState values: contact=${formState.contact}, country=${formState.country}, regionCode=${formState.regionCode}, region=${formState.region}, cityId=${formState.cityId}, city=${formState.city}")
            Log.i("PromoFragment", "checkPendingPromoJson: from=${formState.from}, to=${formState.to}, alpha=${formState.alpha}")
            Log.i("PromoFragment", "checkPendingPromoJson: lightPortraitUrl=${formState.previewLightPortraitUrl}")
            Log.i("PromoFragment", "checkPendingPromoJson: lightLandscapeUrl=${formState.previewLightLandscapeUrl}")
            Log.i("PromoFragment", "checkPendingPromoJson: lightAlpha=${formState.previewLightAlpha}, lightColor=${formState.previewLightColor}")
            Log.i("PromoFragment", "checkPendingPromoJson: darkPortraitUrl=${formState.previewDarkPortraitUrl}")
            Log.i("PromoFragment", "checkPendingPromoJson: darkLandscapeUrl=${formState.previewDarkLandscapeUrl}")
            Log.i("PromoFragment", "checkPendingPromoJson: darkAlpha=${formState.previewDarkAlpha}, darkColor=${formState.previewDarkColor}")
            Log.i("PromoFragment", "checkPendingPromoJson: externalUrl=${formState.externalUrl}")
            Log.i("PromoFragment", "checkPendingPromoJson: emojiButtonText=${formState.emojiButtonText}, emojiSizeSp=${formState.emojiSizeSp}, emojiMirrored=${formState.emojiMirrored}, emojiHorizontalOffset=${formState.emojiHorizontalOffset}")
            
            // Заполнить все 20 полей ViewModel
            viewModel.placementContact.value = formState.contact
            viewModel.placementCountry.value = formState.country
            viewModel.placementRegionCode.value = formState.regionCode
            viewModel.placementRegion.value = formState.region
            viewModel.placementCityId.value = formState.cityId
            viewModel.placementCity.value = formState.city
            viewModel.placementPostalCode.value = formState.postalCode
            viewModel.placementFrom.value = formState.from
            viewModel.placementTo.value = formState.to
            viewModel.placementAlpha.value = formState.alpha
            viewModel.previewLightPortraitUrl.value = formState.previewLightPortraitUrl
            viewModel.previewLightLandscapeUrl.value = formState.previewLightLandscapeUrl
            viewModel.previewLightAlpha.value = formState.previewLightAlpha
            viewModel.previewLightColor.value = formState.previewLightColor
            viewModel.previewDarkPortraitUrl.value = formState.previewDarkPortraitUrl
            viewModel.previewDarkLandscapeUrl.value = formState.previewDarkLandscapeUrl
            viewModel.previewDarkAlpha.value = formState.previewDarkAlpha
            viewModel.previewDarkColor.value = formState.previewDarkColor
            viewModel.externalUrl.value = formState.externalUrl
            viewModel.emojiButtonText.value = formState.emojiButtonText
            viewModel.emojiSizeSp.value = formState.emojiSizeSp
            viewModel.emojiMirrored.value = formState.emojiMirrored
            viewModel.emojiHorizontalOffset.value = formState.emojiHorizontalOffset
            
            Log.i("PromoFragment", "checkPendingPromoJson: all LiveData values set")
        } else {
            Log.w("PromoFragment", "checkPendingPromoJson: parseApplicationMessage returned null — JSON format mismatch")
        }

        // НЕ очищать pending JSON — он нужен для ConversationFragment
        // Очистка происходит в ConversationFragment после использования
        
        // Принудительно обновить UI если JSON был из чата
        forceUpdateUiFromViewModel()
    }

    /** Принудительно обновить UI полями из ViewModel (когда LiveData уже заполнен до подписки) */
    private fun forceUpdateUiFromViewModel() {
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: START")
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: placementContact=${viewModel.placementContact.value}")
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: externalUrl=${viewModel.externalUrl.value}")
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: placementFrom=${viewModel.placementFrom.value}")
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: placementTo=${viewModel.placementTo.value}")
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: previewLightPortraitUrl=${viewModel.previewLightPortraitUrl.value}")
        
        // Data binding поля — принудительно обновить
        val contactView = binding.root.findViewById<androidx.appcompat.widget.AppCompatEditText>(R.id.placement_contact)
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: contactView found=${contactView != null}")
        contactView?.setText(viewModel.placementContact.value ?: "")
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: contactView.setText done")
        
        val externalUrlView = binding.root.findViewById<androidx.appcompat.widget.AppCompatEditText>(R.id.ad_external_url)
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: externalUrlView found=${externalUrlView != null}")
        externalUrlView?.setText(viewModel.externalUrl.value ?: "")
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: externalUrlView.setText done")
        
        val fromView = binding.root.findViewById<TextView>(R.id.placement_from)
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: fromView found=${fromView != null}")
        fromView?.text = viewModel.placementFrom.value ?: ""
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: fromView.text set")
        
        val toView = binding.root.findViewById<TextView>(R.id.placement_to)
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: toView found=${toView != null}")
        toView?.text = viewModel.placementTo.value ?: ""
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: toView.text set")
        
        // Preview image — только если previewImage уже инициализирован
        val previewUrl = viewModel.previewLightPortraitUrl.value
        Log.i("PromoFragment", "forceUpdateUiFromViewModel: previewUrl=$previewUrl")
        if (!previewUrl.isNullOrEmpty() && ::previewImage.isInitialized) {
            val cacheBustUrl = if (previewUrl.contains("?")) "$previewUrl&_cb=${System.currentTimeMillis()}" else "$previewUrl?_cb=${System.currentTimeMillis()}"
            previewImage.load(cacheBustUrl) {
                memoryCachePolicy(CachePolicy.DISABLED)
                diskCachePolicy(CachePolicy.DISABLED)
                crossfade(true)
                listener(
                    onError = { _, _ -> previewImage.visibility = View.GONE },
                    onSuccess = { _, _ -> previewImage.visibility = View.VISIBLE }
                )
            }
        }
    }

    /** Показать диалог выбора цвета (3 SeekBar для R/G/B) */
    private fun showColorPickerDialog(currentColor: String, onColorSelected: (String) -> Unit) {
        val dialog = Dialog(requireContext())
        dialog.setContentView(R.layout.color_picker_dialog)
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.9).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT
        )

        val rText = dialog.findViewById<TextView>(R.id.color_picker_r_text)
        val gText = dialog.findViewById<TextView>(R.id.color_picker_g_text)
        val bText = dialog.findViewById<TextView>(R.id.color_picker_b_text)
        val preview = dialog.findViewById<View>(R.id.color_picker_preview)
        val okButton = dialog.findViewById<TextView>(R.id.color_picker_ok)
        val cancelButton = dialog.findViewById<TextView>(R.id.color_picker_cancel)

        val safeColor = try {
            Color.parseColor(currentColor)
        } catch (e: Exception) {
            Color.GRAY
        }
        val r = Color.red(safeColor)
        val g = Color.green(safeColor)
        val b = Color.blue(safeColor)

        val rBar = dialog.findViewById<SeekBar>(R.id.color_picker_r)
        val gBar = dialog.findViewById<SeekBar>(R.id.color_picker_g)
        val bBar = dialog.findViewById<SeekBar>(R.id.color_picker_b)

        rBar.progress = r
        gBar.progress = g
        bBar.progress = b

        rText.text = "R: $r"
        gText.text = "G: $g"
        bText.text = "B: $b"

        fun updatePreview() {
            val newColor = Color.rgb(rBar.progress, gBar.progress, bBar.progress)
            preview.setBackgroundColor(newColor)
        }
        updatePreview()

        rBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                rText.text = "R: $progress"
                updatePreview()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        gBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                gText.text = "G: $progress"
                updatePreview()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        bBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                bText.text = "B: $progress"
                updatePreview()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        okButton.setOnClickListener {
            val newColor = Color.rgb(rBar.progress, gBar.progress, bBar.progress)
            val hex = String.format("#%06X", 0xFFFFFF and newColor)
            onColorSelected(hex)
            dialog.dismiss()
        }

        cancelButton.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    /** Показать диалог полученной заявки */
    private fun showIncomingApplicationDialog(formState: org.linphone.ui.main.promo.viewmodel.PromoFormState) {
        val dialog = Dialog(requireContext())
        dialog.setContentView(R.layout.incoming_application_dialog)
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.9).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT
        )

        val contactText = dialog.findViewById<TextView>(R.id.incoming_contact_text)
        val countryText = dialog.findViewById<TextView>(R.id.incoming_country_text)
        val regionText = dialog.findViewById<TextView>(R.id.incoming_region_text)
        val cityText = dialog.findViewById<TextView>(R.id.incoming_city_text)
        val fromText = dialog.findViewById<TextView>(R.id.incoming_from_text)
        val toText = dialog.findViewById<TextView>(R.id.incoming_to_text)
        val applyButton = dialog.findViewById<TextView>(R.id.incoming_apply_button)
        val cancelButton = dialog.findViewById<TextView>(R.id.incoming_cancel_button)

        contactText.text = formState.contact
        countryText.text = formState.country
        regionText.text = formState.region
        cityText.text = formState.city
        fromText.text = formState.from
        toText.text = formState.to

        applyButton.setOnClickListener {
            // Заполнить все 20 полей ViewModel
            viewModel.placementContact.value = formState.contact
            viewModel.placementCountry.value = formState.country
            viewModel.placementRegionCode.value = formState.regionCode
            viewModel.placementRegion.value = formState.region
            viewModel.placementCityId.value = formState.cityId
            viewModel.placementCity.value = formState.city
            viewModel.placementFrom.value = formState.from
            viewModel.placementTo.value = formState.to
            viewModel.placementAlpha.value = formState.alpha
            viewModel.previewLightPortraitUrl.value = formState.previewLightPortraitUrl
            viewModel.previewLightLandscapeUrl.value = formState.previewLightLandscapeUrl
            viewModel.previewLightAlpha.value = formState.previewLightAlpha
            viewModel.previewLightColor.value = formState.previewLightColor
            viewModel.previewDarkPortraitUrl.value = formState.previewDarkPortraitUrl
            viewModel.previewDarkLandscapeUrl.value = formState.previewDarkLandscapeUrl
            viewModel.previewDarkAlpha.value = formState.previewDarkAlpha
            viewModel.previewDarkColor.value = formState.previewDarkColor
            viewModel.externalUrl.value = formState.externalUrl
            viewModel.emojiButtonText.value = formState.emojiButtonText
            viewModel.emojiSizeSp.value = formState.emojiSizeSp
            viewModel.emojiMirrored.value = formState.emojiMirrored
            viewModel.emojiHorizontalOffset.value = formState.emojiHorizontalOffset

            // Сформировать JSON и навигировать на экран «Новая беседа»
            val geoState = viewModel.geoState.value
            val json = viewModel.buildApplicationMessage(
                viewModel.placementContact.value ?: "",
                geoState.selectedCountryCode,
                geoState.selectedRegionId.toString(), geoState.selectedRegionName,
                geoState.selectedCityId.toString(), geoState.selectedCityName,
                viewModel.placementPostalCode.value ?: "",
                viewModel.placementFrom.value ?: "",
                viewModel.placementTo.value ?: "",
                viewModel.placementAlpha.value ?: 0.25f,
                viewModel.previewLightPortraitUrl.value ?: "",
                viewModel.previewLightLandscapeUrl.value ?: "",
                viewModel.previewLightAlpha.value ?: 0.25f,
                viewModel.previewLightColor.value ?: "#808080",
                viewModel.previewDarkPortraitUrl.value ?: "",
                viewModel.previewDarkLandscapeUrl.value ?: "",
                viewModel.previewDarkAlpha.value ?: 0.25f,
                viewModel.previewDarkColor.value ?: "#808080",
                viewModel.externalUrl.value ?: "",
                viewModel.emojiButtonText.value ?: "🎞️",
                viewModel.emojiSizeSp.value ?: 45,
                viewModel.emojiMirrored.value ?: false,
                viewModel.emojiHorizontalOffset.value ?: 0
            )
            sharedViewModel.pendingPromoJson = json

            dialog.dismiss()

            // Навигация на экран создания беседы (как в startConversationEvent)
            requireView().findNavController().navigate(R.id.action_promoFragment_to_startConversationFragment)
        }

        cancelButton.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

}
