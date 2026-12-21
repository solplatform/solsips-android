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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.linphone.LinphoneApplication
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.core.tools.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Glue between [PinchAudioBridge] (Android audio I/O, driven by the XMobile Translate sound card)
 * and the Pinch websockets in [PinchClient].
 *
 * Two independent sessions are used, so both directions can be translated at the same time:
 *  - outgoing: the microphone goes to Pinch and the translated microphone is what the sound card
 *              hands over to the SDK, i.e. what the other party hears;
 *  - incoming: the audio decoded by the SDK goes to Pinch and the translated counterpart is mixed
 *              back into what the user hears.
 *
 * Each device translates the directions its own settings ask for, whatever the other party does: no
 * translation is agreed on the wire (see docs/PINCH_TRANSLATION.md §«Правила перевода»). A call between
 * two devices that both have the translation on therefore runs the voice through two models, until one
 * of the two users turns its translation off with the button of the call screen.
 *
 * A session cannot be reconfigured once open, so a direction whose socket dies is reopened (a few
 * attempts, then it is given up on). Sample rates: the sound card works at [cardSampleRate], Pinch
 * at 16000 Hz in and 24000 Hz out, so each direction has its own resampler.
 */
object PinchTranslator {
    private const val TAG = "[Pinch Translator]"

    /** A session that dies is reopened this many times before its direction is given up on. */
    private const val MAX_ATTEMPTS = 3

    private const val RETRY_DELAY_MS = 2_000L

    private enum class Direction(val label: String) {
        OUTGOING("outgoing"),
        INCOMING("incoming")
    }

    /**
     * The two audio directions of a conversation, as the device that translates them sees them:
     * `outgoing` is the voice this device sends, `incoming` the voice it receives.
     */
    data class Directions(val outgoing: Boolean, val incoming: Boolean) {
        val any: Boolean get() = outgoing || incoming

        override fun toString(): String = buildList {
            if (outgoing) add("out")
            if (incoming) add("in")
        }.joinToString(",").ifEmpty { "none" }

        companion object {
            val NONE = Directions(outgoing = false, incoming = false)
        }
    }

    /** Languages, voice and directions the sessions that are running were opened with. */
    private data class SessionSettings(
        val sourceLanguage: String,
        val targetLanguage: String,
        val voiceId: String,
        val outgoing: Boolean,
        val incoming: Boolean
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile private var running = false

    @Volatile private var translateOutgoing = false

    @Volatile private var translateIncoming = false

    @Volatile private var cardSampleRate = PinchClient.INPUT_SAMPLE_RATE

    /**
     * What the sessions that are running were opened with, or null when none is: a settings change that
     * touches nothing of it does not need the sessions to be opened again (see [reconfigure]).
     */
    private var runningSettings: SessionSettings? = null

    private var client: PinchClient? = null

    private var outgoingConnection: PinchClient.Connection? = null
    private var incomingConnection: PinchClient.Connection? = null

    private var outgoingResampler: LinearResampler? = null
    private var incomingResampler: LinearResampler? = null

    private var outgoingAttempts = 0
    private var incomingAttempts = 0

    val isRunning: Boolean get() = running

    /**
     * True when the microphone is actually replaced by the translated voice, i.e. the outgoing
     * session is opened and the server said it is ready. Until then the sound card keeps passing the
     * raw microphone to the SDK, so a session that is still starting (or being retried) never mutes
     * the call.
     */
    val isTranslatingOutgoing: Boolean
        get() = running && translateOutgoing && outgoingConnection?.isServerReady == true

    /**
     * True when what the user hears includes the translated voice of the other party, i.e. the
     * incoming session is opened and ready. Until then the original voice is played untouched.
     */
    val isTranslatingIncoming: Boolean
        get() = running && translateIncoming && incomingConnection?.isServerReady == true

    /**
     * Directions the settings of this device ask it to translate. What the other party translates does
     * not change anything here: nothing is agreed between the two ends (see [willRun]).
     */
    fun configuredDirections(): Directions {
        if (!corePreferences.pinchTranslationEnabled) return Directions.NONE
        if (corePreferences.pinchApiKey.isBlank()) return Directions.NONE
        return Directions(
            outgoing = corePreferences.pinchTranslateOutgoing && canTranslateOutgoing(),
            incoming = corePreferences.pinchTranslateIncoming && canTranslateIncoming()
        )
    }

    /**
     * True when this side has something to translate. Used to decide whether the XMobile Translate sound
     * card must be selected for a call: no point in taking over the microphone and the speaker when there
     * is nothing to translate with.
     */
    fun willRun(): Boolean = configuredDirections().any

    /**
     * True when the settings are complete enough for at least one direction to be translated, the
     * master switch aside (the API key and the languages are there). Used to know whether the
     * translation can be turned on at all while a call is going on.
     */
    fun isConfigured(): Boolean =
        corePreferences.pinchApiKey.isNotBlank() && (canTranslateOutgoing() || canTranslateIncoming())

    /**
     * Applies new settings to a translation that is running, without touching the sound card: the
     * sessions become the ones of the directions of [configuredDirections], with the current languages
     * and voice. Called when the user changes the settings while a call is going on (see
     * [PinchCallIntegration]); nothing is opened again when the settings that are used did not change.
     */
    @WorkerThread
    fun reconfigure() {
        val settings = SessionSettings(
            corePreferences.pinchSourceLanguage,
            corePreferences.pinchTargetLanguage,
            corePreferences.pinchVoiceId,
            translateOutgoing,
            translateIncoming
        )
        if (settings == runningSettings) {
            Log.i("$TAG The running translation uses these settings already, nothing to do")
            return
        }

        Log.i("$TAG The settings of the translation changed, opening the sessions again")
        start(cardSampleRate)
    }

    /** Outgoing needs both languages: the one I speak and the one the other party must hear in. */
    private fun canTranslateOutgoing(): Boolean = corePreferences.pinchSourceLanguage.isNotBlank() &&
        PinchLanguages.isVoiceOutput(corePreferences.pinchTargetLanguage)

    /**
     * Incoming translates the other party into my language, so my language has to be known: `auto`
     * only tells Pinch which language is being spoken, not which one to translate into.
     */
    private fun canTranslateIncoming(): Boolean =
        PinchLanguages.isVoiceOutput(corePreferences.pinchTargetLanguage) &&
            PinchLanguages.isVoiceOutput(corePreferences.pinchSourceLanguage)

    /**
     * Starts the translation for a call. Never throws: on any error the call simply keeps its normal
     * audio, and an explicit log line says why.
     */
    @WorkerThread
    fun start(sampleRate: Int) {
        stop()

        if (!corePreferences.pinchTranslationEnabled) {
            Log.i("$TAG Translation is disabled in the settings")
            return
        }
        val directions = configuredDirections()
        translateOutgoing = directions.outgoing
        translateIncoming = directions.incoming
        if (!translateOutgoing && !translateIncoming) {
            Log.w(
                "$TAG Nothing to translate: languages [${corePreferences.pinchSourceLanguage}] -> " +
                    "[${corePreferences.pinchTargetLanguage}], no direction is enabled"
            )
            return
        }

        val apiKey = corePreferences.pinchApiKey
        if (apiKey.isBlank()) {
            Log.w("$TAG No Pinch API key configured, translation is skipped")
            return
        }

        cardSampleRate = if (sampleRate > 0) sampleRate else PinchClient.INPUT_SAMPLE_RATE
        client = PinchClient(apiKey)
        outgoingAttempts = 0
        incomingAttempts = 0
        running = true
        runningSettings = SessionSettings(
            corePreferences.pinchSourceLanguage,
            corePreferences.pinchTargetLanguage,
            corePreferences.pinchVoiceId,
            translateOutgoing,
            translateIncoming
        )
        Log.i(
            "$TAG Starting the translation (outgoing=$translateOutgoing, " +
                "incoming=$translateIncoming, card rate=${cardSampleRate}Hz)"
        )

        scope.launch {
            if (translateOutgoing) startDirection(Direction.OUTGOING)
            if (translateIncoming) startDirection(Direction.INCOMING)
            if (!running) stop()
        }
    }

    /**
     * Opens the Pinch session of one direction: each direction has its own session, because their
     * languages are mirrored and a session cannot be reconfigured once open.
     *
     * Blocking (one REST call), always called from [scope].
     */
    private fun startDirection(direction: Direction) {
        val client = client ?: return
        val sourceLanguage = corePreferences.pinchSourceLanguage
        val targetLanguage = corePreferences.pinchTargetLanguage
        val voiceId = corePreferences.pinchVoiceId

        try {
            when (direction) {
                Direction.OUTGOING -> {
                    // I speak [sourceLanguage], the other party must hear [targetLanguage].
                    val params = PinchClient.SessionParams(
                        sourceLanguage = sourceLanguage,
                        targetLanguage = targetLanguage,
                        voiceId = voiceId
                    )
                    outgoingResampler = LinearResampler(cardSampleRate, PinchClient.INPUT_SAMPLE_RATE)
                    outgoingConnection = client.Connection(
                        client.requestSession(params),
                        outgoingListener
                    ).also { it.connect() }
                }
                Direction.INCOMING -> {
                    // The other party speaks [targetLanguage], I must hear [sourceLanguage].
                    val params = PinchClient.SessionParams(
                        sourceLanguage = targetLanguage,
                        targetLanguage = sourceLanguage,
                        voiceId = voiceId
                    )
                    incomingResampler = LinearResampler(PinchClient.OUTPUT_SAMPLE_RATE, cardSampleRate)
                    incomingConnection = client.Connection(
                        client.requestSession(params),
                        incomingListener
                    ).also { it.connect() }
                }
            }
            Log.i("$TAG The ${direction.label} translation session is opened")
        } catch (exception: Exception) {
            Log.e("$TAG Could not start the ${direction.label} translation: ${exception.message}")
            disable(direction, "the session could not be opened")
        }
    }

    /**
     * A session ended on its own (network, server restart, rejected parameters): reopen it, and give
     * its direction up after [MAX_ATTEMPTS]. Called by the listeners, from the websocket threads.
     */
    private fun handleClosed(direction: Direction, reason: String) {
        if (!running) return

        val attempts = when (direction) {
            Direction.OUTGOING -> outgoingAttempts
            Direction.INCOMING -> incomingAttempts
        }
        if (attempts >= MAX_ATTEMPTS) {
            disable(direction, "gave up after $attempts attempts")
            return
        }

        when (direction) {
            Direction.OUTGOING -> {
                outgoingAttempts++
                outgoingConnection = null
            }
            Direction.INCOMING -> {
                incomingAttempts++
                incomingConnection = null
            }
        }
        Log.i(
            "$TAG Restarting the ${direction.label} translation " +
                "(attempt ${attempts + 1} of $MAX_ATTEMPTS): $reason"
        )
        scope.launch {
            delay(RETRY_DELAY_MS)
            if (!running) return@launch
            startDirection(direction)
        }
    }

    /**
     * Stops using Pinch for one direction: the call keeps going with untranslated audio, and the
     * user is told, so the feature never looks "silently off".
     */
    private fun disable(direction: Direction, reason: String) {
        Log.e("$TAG The ${direction.label} translation is unavailable: $reason")
        when (direction) {
            Direction.OUTGOING -> {
                translateOutgoing = false
                outgoingConnection = null
                outgoingResampler = null
            }
            Direction.INCOMING -> {
                translateIncoming = false
                incomingConnection = null
                incomingResampler = null
            }
        }
        if (!translateOutgoing && !translateIncoming) {
            Log.w("$TAG No direction is translated anymore, the call keeps its normal audio")
            notifyUnavailable(reason)
        }
    }

    /** Makes an unavailable translation visible: the call audio itself keeps working. */
    private fun notifyUnavailable(reason: String) {
        val context = LinphoneApplication.coreContext.context
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(
                context,
                context.getString(R.string.pinch_translation_unavailable_toast, reason),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun stop() {
        if (running) Log.i("$TAG Stopping the translation")
        running = false
        translateOutgoing = false
        translateIncoming = false
        outgoingConnection?.close()
        outgoingConnection = null
        incomingConnection?.close()
        incomingConnection = null
        outgoingResampler = null
        incomingResampler = null
        outgoingAttempts = 0
        incomingAttempts = 0
        runningSettings = null
        client = null
        scope.coroutineContext.cancelChildren()
    }

    /** Microphone audio (16 bit PCM, [PinchClient.INPUT_SAMPLE_RATE] Hz, mono) to translate. */
    fun sendOutgoingPcm16k(pcm: ByteArray) {
        outgoingConnection?.sendAudio(pcm)
    }

    /** Audio of the other party (16 bit PCM, [PinchClient.INPUT_SAMPLE_RATE] Hz, mono). */
    fun sendIncomingPcm16k(pcm: ByteArray) {
        incomingConnection?.sendAudio(pcm)
    }

    private val outgoingListener = object : PinchClient.Listener {
        override fun onReady() {
            Log.i("$TAG The outgoing translation is ready")
        }

        override fun onTranslatedAudio(pcmFloat: ByteArray) {
            val resampled = outgoingResampler?.resample(floatToPcm16(pcmFloat)) ?: return
            PinchAudioBridge.onTranslatedOutgoingPcm(resampled)
        }

        override fun onTranscript(translated: Boolean, text: String) {
            Log.i("$TAG Outgoing ${if (translated) "translated" else "recognised"} transcript: $text")
        }

        override fun onServerMessage(text: String) {
            Log.i("$TAG Outgoing session message: $text")
        }

        override fun onError(message: String) {
            Log.e("$TAG The outgoing translation failed: $message")
        }

        override fun onClosed(reason: String) {
            Log.w("$TAG The outgoing session ended: $reason")
            handleClosed(Direction.OUTGOING, reason)
        }
    }

    private val incomingListener = object : PinchClient.Listener {
        override fun onReady() {
            Log.i("$TAG The incoming translation is ready")
        }

        override fun onTranslatedAudio(pcmFloat: ByteArray) {
            val resampled = incomingResampler?.resample(floatToPcm16(pcmFloat)) ?: return
            PinchAudioBridge.onTranslatedIncomingPcm(resampled)
        }

        override fun onTranscript(translated: Boolean, text: String) {
            Log.i("$TAG Incoming ${if (translated) "translated" else "recognised"} transcript: $text")
        }

        override fun onServerMessage(text: String) {
            Log.i("$TAG Incoming session message: $text")
        }

        override fun onError(message: String) {
            Log.e("$TAG The incoming translation failed: $message")
        }

        override fun onClosed(reason: String) {
            Log.w("$TAG The incoming session ended: $reason")
            handleClosed(Direction.INCOMING, reason)
        }
    }

    /** Pinch answers 32 bit little endian floats in [-1, 1]; the audio chain is 16 bit PCM. */
    private fun floatToPcm16(pcmFloat: ByteArray): ByteArray {
        val count = pcmFloat.size / 4
        val input = ByteBuffer.wrap(pcmFloat).order(ByteOrder.LITTLE_ENDIAN)
        val output = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until count) {
            val sample = input.float.coerceIn(-1f, 1f)
            output.putShort((sample * 32767f).toInt().toShort())
        }
        return output.array()
    }
}
