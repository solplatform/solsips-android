/*
 * Copyright (c) 2010-2025 Belledonne Communications SARL.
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
package org.linphone.pinch

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.WorkerThread
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.tools.Log

/**
 * Selects the XMobile Translate virtual sound card (libmsxmtrans.so) for a call, and puts the
 * previously used devices back once the call is over.
 *
 * The card is only selected when a translation is actually going to run here
 * ([PinchTranslator.willRun]): a call with the feature disabled, without an API key, or with no
 * direction enabled keeps the regular AAudio devices.
 *
 * The translation can also be turned on or off while a call is going on
 * ([applyTranslationSetting]): only the directions of this device change, nothing is sent to the other
 * party, see docs/PINCH_TRANSLATION.md.
 */
object PinchCallIntegration {
    private const val TAG = "[Pinch Integration]"

    /** Must stay in sync with XMTRANS_CARD_ID in scripts/sdk-patches/msxmtrans/msxmtrans.cpp. */
    const val CARD_ID = "XMTrans: XMobile Translate"

    private var previousInputDevice: AudioDevice? = null
    private var previousOutputDevice: AudioDevice? = null

    /** True once the reason why nothing is translated here was shown for this call. */
    private var nothingTranslatedNotified = false

    /** True once this call was told that the whole build has no sound card. */
    private var noCardNotified = false

    /** True when the sound card of the local SDK build is registered in the core. */
    fun isAvailable(): Boolean = coreContext.core.extendedAudioDevices.any { it.id == CARD_ID }

    @WorkerThread
    fun enableForCall(call: Call) {
        if (!PinchTranslator.willRun()) {
            Log.i("$TAG Nothing is translated by this device, keeping the current audio devices")
            notifyNothingTranslated()
            return
        }

        selectCardForCall(call)
    }

    /**
     * Turns the translation of a call that is already running on or off, as asked from the call screen
     * (or from the settings while a call is going on): the sound card is selected or given back and the
     * Pinch sessions follow the directions of the settings.
     *
     * Only the directions of this device change and nothing is sent to the other party: what the other
     * party translates is its own business (see docs/PINCH_TRANSLATION.md §«Правила перевода»).
     */
    @WorkerThread
    fun applyTranslationSetting(call: Call) {
        val directions = PinchTranslator.configuredDirections()

        if (!directions.any) {
            Log.i("$TAG Nothing is translated by this device anymore, giving the sound card back")
            releaseForCall(call)
            notifyNothingTranslated()
            return
        }

        if (isUsingCard(call)) {
            Log.i("$TAG Translation set to [$directions] for the call in progress")
            PinchTranslator.reconfigure()
            return
        }

        Log.i("$TAG Translation turned on for the call in progress, it will run [$directions]")
        selectCardForCall(call)
    }

    @WorkerThread
    fun restoreForCall(call: Call) {
        // What was said to the user belongs to the call that is over.
        nothingTranslatedNotified = false
        noCardNotified = false
        releaseForCall(call)
    }

    /** True when the audio of [call] already goes through the XMobile Translate sound card. */
    private fun isUsingCard(call: Call): Boolean =
        call.inputAudioDevice?.id == CARD_ID && call.outputAudioDevice?.id == CARD_ID

    private fun selectCardForCall(call: Call) {
        if (isUsingCard(call)) return

        val device = coreContext.core.extendedAudioDevices.firstOrNull { it.id == CARD_ID }
        if (device == null) {
            Log.e("$TAG Sound card [$CARD_ID] is not registered, is the app built with the local SDK?")
            notifyNoCard()
            return
        }

        previousInputDevice = call.inputAudioDevice
        previousOutputDevice = call.outputAudioDevice
        call.inputAudioDevice = device
        call.outputAudioDevice = device
        Log.i("$TAG Translation devices selected for this call")
    }

    /**
     * Stops the translation and gives the sound card back, without forgetting the call: used when the
     * call is over ([restoreForCall]) and when a running call does not translate anymore.
     */
    private fun releaseForCall(call: Call) {
        PinchAudioBridge.stop()
        if (previousInputDevice == null && previousOutputDevice == null) return

        previousInputDevice?.let { call.inputAudioDevice = it }
        previousOutputDevice?.let { call.outputAudioDevice = it }
        previousInputDevice = null
        previousOutputDevice = null
        Log.i("$TAG Previous audio devices restored")
    }

    /**
     * Nothing is translated by this device although the settings are complete: no direction is enabled in
     * the settings (or the languages do not allow one). Told once per call instead of leaving the user
     * with a switch that does nothing; when the settings themselves are incomplete, the settings screen
     * is where it is explained and fixed (see [PinchTranslator.isConfigured]).
     */
    private fun notifyNothingTranslated() {
        if (nothingTranslatedNotified) return
        if (!corePreferences.pinchTranslationEnabled) return
        if (!PinchTranslator.isConfigured()) return
        if (PinchTranslator.configuredDirections().any) return

        nothingTranslatedNotified = true
        val context = coreContext.context
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(
                context,
                R.string.pinch_translation_no_direction_toast,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /**
     * The translation was asked for but the sound card of the local SDK build is not in the core: this
     * APK cannot translate anything, whatever the settings say. Told once per call instead of letting a
     * complete configuration look like it works; the settings screen says the same thing before the call
     * (`settings_translation_no_card_note`).
     */
    private fun notifyNoCard() {
        if (noCardNotified) return
        noCardNotified = true
        val context = coreContext.context
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(
                context,
                R.string.pinch_translation_no_card_toast,
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
