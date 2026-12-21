package org.linphone.ui.main.promo.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import coil3.load
import coil3.request.CachePolicy
import coil3.request.crossfade
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import org.linphone.R
import org.solplatform.solsip.promo.ui.PromoBannerView

/**
 * Диалог рекламного баннера.
 * Показывает изображение, кнопку закрытия (X), клик по изображению открывает внешний URL,
 * кнопка "Скрыть на 24 часа" сохраняет timestamp в SharedPreferences.
 */
class AdBannerDialog : BottomSheetDialogFragment() {

    companion object {
        private const val TAG = "[AdBannerDialog]"
        private const val PREFS_NAME = "promo_prefs"
        private const val KEY_AD_HIDE_UNTIL = "ad_hide_until"
        private const val KEY_POSTAL_CODE = "postal_code"
        private const val HIDE_DURATION_MS = 24L * 60 * 60 * 1000 // 24 часа в миллисекундах
        
        private const val ARG_EXTERNAL_URL = "external_url"
        private const val ARG_FONT_SIZE = "font_size"

        fun show(
            fragmentManager: androidx.fragment.app.FragmentManager,
            externalUrl: String?,
            fontSize: Int
        ) {
            val dialog = AdBannerDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_EXTERNAL_URL, externalUrl)
                    putInt(ARG_FONT_SIZE, fontSize)
                }
            }
            try {
                dialog.show(fragmentManager, TAG)
            } catch (e: IllegalStateException) {
                // Fragment already added — ignore
            }
        }

        /** Сохранить почтовый индекс */
        fun savePostalCode(context: android.content.Context, postalCode: String) {
            val prefs = context.getSharedPreferences(PREFS_NAME, 0)
            prefs.edit().putString(KEY_POSTAL_CODE, postalCode).apply()
        }

        /** Загрузить почтовый индекс */
        fun getPostalCode(context: android.content.Context): String? {
            val prefs = context.getSharedPreferences(PREFS_NAME, 0)
            return prefs.getString(KEY_POSTAL_CODE, null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, com.google.android.material.R.style.ThemeOverlay_MaterialComponents_BottomSheetDialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.promo_ad_banner_dialog, container, false)
        
        // Make the bottom sheet expand to full height for landscape
        dialog?.setOnShowListener { d ->
            val bd = d as com.google.android.material.bottomsheet.BottomSheetDialog
            val bottomSheet = bd.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.peekHeight = ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
        
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        val externalUrl = arguments?.getString(ARG_EXTERNAL_URL)
        val fontSize = arguments?.getInt(ARG_FONT_SIZE, 14) ?: 14
        
        val closeButton = view.findViewById<ImageView>(R.id.close_button)
        val adImage = view.findViewById<ImageView>(R.id.ad_image)
        val hideButton = view.findViewById<TextView>(R.id.hide_button)
        val postalCodeInput = view.findViewById<android.widget.EditText>(R.id.postal_code_input)
        
        // Скрываем поле postal code если printLogsInLogcat выключен
        val printLogsEnabled = org.linphone.LinphoneApplication.corePreferences.printLogsInLogcat
        postalCodeInput.visibility = if (printLogsEnabled) View.VISIBLE else View.GONE
        
        // Применяем размер шрифта к кнопке "Скрыть"
        hideButton.textSize = fontSize.toFloat()
        
        // Загружаем сохранённый postal code
        val savedPostalCode = getPostalCode(requireContext())
        if (!savedPostalCode.isNullOrEmpty()) {
            postalCodeInput.setText(savedPostalCode)
        }
        
        // Сохраняем postal code при изменении
        postalCodeInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: android.text.Editable?) {
                savePostalCode(requireContext(), s?.toString() ?: "")
            }
        })
        
        // Загружаем изображение — всегда берём актуальный URL из PromoBannerView (учитывает ориентацию)
        loadAdImage(adImage)
        
        // Кнопка закрытия — просто dismiss (реклама остаётся видимой)
        closeButton.setOnClickListener {
            dismiss()
        }
        
        // Клик по изображению — открываем внешний URL
        adImage.setOnClickListener {
            if (!externalUrl.isNullOrEmpty()) {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(externalUrl))
                    startActivity(intent)
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "Failed to open URL: $externalUrl", e)
                }
            } else {
                // Если URL пустой — просто закрываем диалог
                dismiss()
            }
        }
        
        // Кнопка "Скрыть на 24 часа"
        hideButton.setOnClickListener {
            val prefs = requireContext().getSharedPreferences(PREFS_NAME, 0)
            val hideUntil = System.currentTimeMillis() + HIDE_DURATION_MS
            prefs.edit().putLong(KEY_AD_HIDE_UNTIL, hideUntil).apply()
            
            // Обновляем PromoBannerView на активном экране чтобы он сразу скрылся
            val parentFragment = parentFragment
            if (parentFragment != null) {
                val bannerView = parentFragment.view?.findViewById<org.solplatform.solsip.promo.ui.PromoBannerView>(R.id.promo_banner)
                if (bannerView != null) {
                    org.solplatform.solsip.promo.ui.PromoBannerView.loadPromo(bannerView)
                } else {
                    activity?.findViewById<org.solplatform.solsip.promo.ui.PromoBannerView>(R.id.promo_banner)?.let {
                        org.solplatform.solsip.promo.ui.PromoBannerView.loadPromo(it)
                    }
                }
            }
            
            dismiss()
        }
    }

    /**
     * Загрузить изображение рекламы — всегда берём актуальный URL для текущей ориентации.
     */
    private fun loadAdImage(adImage: ImageView) {
        val context = requireContext()
        val imageUrl = PromoBannerView.getImageUrlForTheme(context)
        
        if (!imageUrl.isNullOrEmpty()) {
            // Cache-busting: каждый раз уникальный URL чтобы обходить все кэши
            val loadUrl = "$imageUrl?_cb=${System.currentTimeMillis()}"
            adImage.load(loadUrl) {
                memoryCachePolicy(CachePolicy.DISABLED)
                diskCachePolicy(CachePolicy.DISABLED)
                crossfade(true)
                listener(
                    onError = { _, _ ->
                        adImage.visibility = View.GONE
                    },
                    onSuccess = { _, _ ->
                        adImage.visibility = View.VISIBLE
                    }
                )
            }
        } else {
            adImage.visibility = View.GONE
        }
    }

    /**
     * Проверить, не скрыт ли баннер на 24 часа.
     * Возвращает true если баннер скрыт и не должен показываться.
     */
    fun isAdHidden(context: android.content.Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, 0)
        val hideUntil = prefs.getLong(KEY_AD_HIDE_UNTIL, 0L)
        return System.currentTimeMillis() < hideUntil
    }
}
