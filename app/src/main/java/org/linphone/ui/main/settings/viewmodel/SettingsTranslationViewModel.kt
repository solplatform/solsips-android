/*
 * Copyright (c) 2026 XMobile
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
package org.linphone.ui.main.settings.viewmodel

import androidx.annotation.UiThread
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.linphone.LinphoneApplication
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.core.tools.Log
import org.linphone.pinch.PinchAudioBridge
import org.linphone.pinch.PinchCallIntegration
import org.linphone.pinch.PinchLanguages
import org.linphone.pinch.PinchVoices
import org.linphone.ui.GenericViewModel

/**
 * Settings of the real time voice translation (Pinch), stored in the `[pinch]` section of the
 * configuration file (see CorePreferences and docs/PINCH_TRANSLATION.md).
 *
 * The languages offered come from [PinchLanguages]: only the ones with a voice output can be
 * translated into speech, so only those are proposed as the language of the other party. The voices
 * offered come from [PinchVoices], i.e. from the Pinch voice library itself, so what the screen shows
 * is exactly what the sessions accept.
 */
@UiThread
class SettingsTranslationViewModel : GenericViewModel() {
    companion object {
        private const val TAG = "[Settings Translation ViewModel]"
    }

    val enabled = MutableLiveData<Boolean>()

    /**
     * False when the core has no “XMobile Translate” sound card, i.e. when the running APK was built
     * without the local SDK: the screen says so instead of letting the user guess why a complete
     * configuration translates nothing (see docs/PINCH_TRANSLATION.md).
     */
    val cardAvailable = MutableLiveData<Boolean>()

    /** Two way bound to the API key field, persisted by [updateApiKey]. */
    val apiKey = MutableLiveData<String>()

    val translateOutgoing = MutableLiveData<Boolean>()
    val translateIncoming = MutableLiveData<Boolean>()

    val originalVoiceMixText = MutableLiveData<String>()
    val originalVoiceMixLabel = MutableLiveData<String>()

    /** True when my language is automatic, i.e. nothing can be translated into it. */
    val incomingNeedsLanguage = MutableLiveData<Boolean>()

    val sourceLanguageIndex = MutableLiveData<Int>()
    val targetLanguageIndex = MutableLiveData<Int>()

    /** "Detect automatically" first, then every language Pinch speaks. */
    val sourceLanguageLabels = arrayListOf<String>()
    val sourceLanguageValues = arrayListOf<String>()

    /** Only languages with a voice, they are the only possible translation targets. */
    val targetLanguageLabels = arrayListOf<String>()
    val targetLanguageValues = arrayListOf<String>()

    /**
     * Selected entry of the voice dropdown: `auto` matches each speaker with the voice of the Pinch
     * library that sounds like them, the empty value leaves the choice to the server.
     */
    val voiceIndex = MutableLiveData<Int>()

    /** "Auto", then the default voice, then the whole voice library of Pinch. */
    val voiceLabels = arrayListOf<String>()
    val voiceValues = arrayListOf<String>()

    /** Bumped every time [voiceLabels] changes, so the screen rebuilds its dropdown. */
    val voiceListVersion = MutableLiveData<Int>()

    /** Why the voice library could not be read, shown as is (null as long as it is usable). */
    val voiceListError = MutableLiveData<String?>()

    /** Voice stored in the configuration, kept until the library is known to resolve it. */
    private var pendingVoiceId: String? = null

    private val context get() = LinphoneApplication.coreContext.context

    init {
        reloadLanguages()
        reloadVoices()
        reload()
    }

    private fun reloadLanguages() {
        sourceLanguageLabels.clear()
        sourceLanguageValues.clear()
        targetLanguageLabels.clear()
        targetLanguageValues.clear()

        sourceLanguageLabels.add(context.getString(R.string.settings_translation_auto_language))
        sourceLanguageValues.add(PinchLanguages.AUTO)
        for (language in PinchLanguages.VOICE_OUTPUT) {
            sourceLanguageLabels.add(language.label)
            sourceLanguageValues.add(language.code)
            targetLanguageLabels.add(language.label)
            targetLanguageValues.add(language.code)
        }
    }

    @UiThread
    fun reload() {
        val preferences = corePreferences
        enabled.value = preferences.pinchTranslationEnabled
        // The sound card belongs to the SDK build, not to the settings: when it is missing the screen
        // shows why nothing will be translated instead of leaving that to the log.
        cardAvailable.value = PinchCallIntegration.isAvailable()
        apiKey.value = preferences.pinchApiKey
        translateOutgoing.value = preferences.pinchTranslateOutgoing
        translateIncoming.value = preferences.pinchTranslateIncoming
        updateMix(preferences.pinchOriginalVoiceMixPercent)

        // A stored language that Pinch cannot serve (older configuration, changed catalogue) is
        // replaced by a supported one and written back: the UI must never show a value that would
        // make the sessions fail.
        val sourceIndex = sourceLanguageValues.indexOf(preferences.pinchSourceLanguage)
        if (sourceIndex < 0) {
            Log.w(
                "$TAG Stored source language [${preferences.pinchSourceLanguage}] is unknown, " +
                    "using automatic detection"
            )
            setSourceLanguage(0)
        } else {
            sourceLanguageIndex.value = sourceIndex
        }
        val targetIndex = targetLanguageValues.indexOf(preferences.pinchTargetLanguage)
        if (targetIndex < 0) {
            Log.w(
                "$TAG Stored language [${preferences.pinchTargetLanguage}] has no voice output, " +
                    "using English"
            )
            setTargetLanguage(targetLanguageValues.indexOf("en").coerceAtLeast(0))
        } else {
            targetLanguageIndex.value = targetIndex
        }
        updateIncomingAvailability()
    }

    @UiThread
    fun toggleEnabled() {
        val newValue = enabled.value != true
        enabled.value = newValue
        corePreferences.pinchTranslationEnabled = newValue
        Log.i("$TAG Real time translation ${if (newValue) "enabled" else "disabled"}")
        applyToCurrentCall()
    }

    @UiThread
    fun toggleTranslateOutgoing() {
        val newValue = translateOutgoing.value != true
        translateOutgoing.value = newValue
        corePreferences.pinchTranslateOutgoing = newValue
        applyToCurrentCall()
    }

    @UiThread
    fun toggleTranslateIncoming() {
        val newValue = translateIncoming.value != true
        translateIncoming.value = newValue
        corePreferences.pinchTranslateIncoming = newValue
        updateIncomingAvailability()
        applyToCurrentCall()
    }

    @UiThread
    fun setSourceLanguage(index: Int) {
        val code = sourceLanguageValues.getOrNull(index) ?: return
        if (code == corePreferences.pinchSourceLanguage) return
        corePreferences.pinchSourceLanguage = code
        sourceLanguageIndex.value = index
        updateIncomingAvailability()
        Log.i("$TAG My language is now [$code]")
        applyToCurrentCall()
    }

    @UiThread
    fun setTargetLanguage(index: Int) {
        val code = targetLanguageValues.getOrNull(index) ?: return
        if (code == corePreferences.pinchTargetLanguage) return
        corePreferences.pinchTargetLanguage = code
        targetLanguageIndex.value = index
        Log.i("$TAG The language of the other party is now [$code]")
        applyToCurrentCall()
    }

    /**
     * Saves the voice picked in the dropdown. The pickers call this while the screen is being set up
     * as well, so a voice that did not change does not reopen the sessions of the call in progress
     * (see [applyToCurrentCall]).
     */
    @UiThread
    fun setVoice(index: Int) {
        val value = voiceValues.getOrNull(index) ?: return
        if (value == corePreferences.pinchVoiceId) return
        corePreferences.pinchVoiceId = value
        voiceIndex.value = index
        Log.i("$TAG Voice of the translation is now [${value.ifBlank { "default" }}]")
        applyToCurrentCall()
    }

    /**
     * Reads the voice library of Pinch ([PinchVoices], once per run) and fills the dropdown. What the
     * stored configuration needs is shown at once, so the screen never shows a voice that is not the
     * stored one; a failure is reported and the saved voice stays in use.
     */
    private fun reloadVoices() {
        voiceListError.value = null
        pendingVoiceId = corePreferences.pinchVoiceId
        val cached = PinchVoices.cachedOrNull()
        buildVoiceList(cached)
        if (cached != null) return

        viewModelScope.launch {
            val voices = try {
                withContext(Dispatchers.IO) { PinchVoices.fetch() }
            } catch (exception: Exception) {
                Log.w("$TAG The voice library of Pinch could not be read: ${exception.message}")
                voiceListError.value = context.getString(
                    R.string.settings_translation_voice_list_error,
                    exception.message ?: exception.toString()
                )
                return@launch
            }
            buildVoiceList(voices)
        }
    }

    /**
     * Rebuilds the dropdown: "auto" (matched to each speaker), the voice chosen by the server, then the
     * library of Pinch. With a null catalogue the list only holds the two first entries and the stored
     * voice, and it is completed by [reloadVoices] when the library has been read.
     */
    private fun buildVoiceList(voices: List<PinchVoices.Voice>?) {
        voiceLabels.clear()
        voiceValues.clear()
        addVoice(PinchVoices.AUTO, context.getString(R.string.settings_translation_voice_auto))
        addVoice(PinchVoices.DEFAULT, context.getString(R.string.settings_translation_voice_default))
        if (voices != null) {
            for (voice in voices) {
                addVoice(voice.id, voice.label)
            }
        }

        val stored = pendingVoiceId ?: corePreferences.pinchVoiceId
        var index = voiceValues.indexOf(stored)
        if (index < 0) {
            // A voice that is not in the list is kept in use and shown as it is: it is never replaced
            // behind the back of the user (see docs/PINCH_TRANSLATION.md).
            addVoice(stored, context.getString(R.string.settings_translation_voice_unknown, stored))
            index = voiceValues.lastIndex
            if (voices != null) {
                Log.w("$TAG Stored voice [$stored] is not in the ${voices.size} voices of Pinch")
            } else {
                Log.i("$TAG Stored voice [$stored] is not in the list yet, the library is being read")
            }
        }
        pendingVoiceId = null
        voiceIndex.value = index
        voiceListVersion.value = (voiceListVersion.value ?: 0) + 1
    }

    private fun addVoice(value: String, label: String) {
        voiceValues.add(value)
        voiceLabels.add(label)
    }

    /**
     * Applies a change of the settings to the call that is going on, if any: the translation is turned
     * on or off and its sessions are opened again as needed ([PinchCallIntegration]). Only the
     * directions of this device change, the other party is not told (see docs/PINCH_TRANSLATION.md).
     */
    private fun applyToCurrentCall() {
        coreContext.postOnCoreThread { core ->
            val call = core.currentCall
            if (call == null) {
                Log.i("$TAG No call in progress, the change will apply to the next one")
                return@postOnCoreThread
            }
            Log.i("$TAG Applying the change to the call in progress")
            PinchCallIntegration.applyTranslationSetting(call)
        }
    }

    /** Called when the screen goes away: the API key field is two way bound to [apiKey]. */
    @UiThread
    fun updateApiKey() {
        val value = apiKey.value.orEmpty().trim()
        if (value == corePreferences.pinchApiKey) return
        corePreferences.pinchApiKey = value
        Log.i("$TAG Pinch API key ${if (value.isBlank()) "cleared" else "updated"}")
        applyToCurrentCall()
    }

    /**
     * Saves the mix level typed in the settings. An unusable value is refused with a visible message
     * and the stored one is put back in the field, instead of being silently replaced.
     */
    @UiThread
    fun updateOriginalVoiceMix(rawValue: String) {
        val value = rawValue.trim().toIntOrNull()
        if (value == null || value !in 0..100) {
            Log.w("$TAG [$rawValue] is not a valid original voice level")
            showRedToast(
                R.string.settings_translation_original_voice_mix_invalid_toast,
                R.drawable.warning_circle
            )
            updateMix(corePreferences.pinchOriginalVoiceMixPercent)
            return
        }
        corePreferences.pinchOriginalVoiceMixPercent = value
        updateMix(value)
        // The mix is used by the sound card at every played frame, so the call in progress follows.
        PinchAudioBridge.setOriginalVoiceMixPercent(value)
    }

    private fun updateMix(value: Int) {
        originalVoiceMixText.value = value.toString()
        originalVoiceMixLabel.value = context.getString(
            R.string.settings_translation_original_voice_mix_value,
            value
        )
    }

    private fun updateIncomingAvailability() {
        val myLanguage = sourceLanguageValues.getOrNull(sourceLanguageIndex.value ?: 0)
        incomingNeedsLanguage.value = myLanguage == PinchLanguages.AUTO
    }
}
