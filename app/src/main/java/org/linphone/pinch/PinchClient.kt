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

import androidx.annotation.WorkerThread
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.linphone.core.tools.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Transport of the Pinch real time speech translation API
 * (https://startpinch.com/docs/api-reference): one REST call that opens a session, then one
 * websocket per direction that carries the audio.
 *
 * Everything Pinch must know is given as query parameters of `GET /v1/session`; the socket itself
 * only carries binary audio frames up and translated audio plus JSON events down. Audio must not be
 * sent before the `{"type":"ready"}` frame, and `{"type":"error"}` always ends the session.
 *
 * Formats, imposed by Pinch:
 *  - audio sent to Pinch: PCM 16 bit signed, little endian, mono, 16000 Hz, 10..40 ms per frame;
 *  - audio received from Pinch: 32 bit float, little endian, mono, 24000 Hz.
 */
class PinchClient(
    private val apiKey: String,
    private val sessionUrl: String = DEFAULT_SESSION_URL
) {
    companion object {
        private const val TAG = "[Pinch Client]"

        const val DEFAULT_SESSION_URL = "https://ws.startpinch.com/v1/session"

        /** Audio format Pinch expects from us. */
        const val INPUT_SAMPLE_RATE = 16000

        /** Audio format Pinch sends back to us. */
        const val OUTPUT_SAMPLE_RATE = 24000

        /**
         * Recognition model. `relay-2` is mandatory for `sourceLanguage=auto` (language detected per
         * utterance) and for `voiceId=auto` (one voice per speaker).
         */
        const val MODEL_NAME = "relay-2"

        /**
         * `stable` sends a final every time a span locks in, which makes the translated voice repeat
         * the beginning of the sentence while the caller listens; `sentence` sends one final per
         * sentence, which is what a conversation needs.
         */
        const val FINALIZE_MODE = "sentence"

        /** Sent to close the current utterance so Pinch translates what has been said so far. */
        private const val FINALIZE_PAYLOAD = "{\"type\":\"finalize\"}"

        private const val FIELD_TYPE = "type"
        private const val FIELD_ERROR = "error"
        private const val FIELD_IS_FINAL = "is_final"
        private const val FIELD_TEXT = "text"

        private const val MESSAGE_TYPE_READY = "ready"
        private const val MESSAGE_TYPE_ERROR = "error"
        private const val MESSAGE_TYPE_ORIGINAL_TRANSCRIPT = "original_transcript"
        private const val MESSAGE_TYPE_TRANSLATED_TRANSCRIPT = "translated_transcript"

        private const val CONNECT_TIMEOUT_S = 15L
        private const val READ_TIMEOUT_S = 0L
        private const val PING_INTERVAL_S = 20L

        /** At most one second of audio (20 ms per frame) waiting to be written to the socket. */
        private const val MAX_QUEUED_FRAMES = 50
    }

    /**
     * Description of one direction of the conversation, sent as query parameters of the session.
     * There is no way to change these once the websocket is open: a new session is needed.
     */
    data class SessionParams(
        /** Language of the audio we send, ISO-639-1, or `auto` (relay-2 only). */
        val sourceLanguage: String,
        /** Language to translate into; must be a language with voice output. */
        val targetLanguage: String,
        /** Voice of the translated speech: numeric id from `/v1/voices`, `auto`, or blank. */
        val voiceId: String = "",
        /** Languages the speech is expected in, comma separated; only read with `auto`. */
        val languageHints: String = "",
        /** Free text (names, jargon) biasing recognition and translation, up to 2000 characters. */
        val context: String = ""
    )

    data class SessionInfo(
        val wsUrl: String,
        val sessionId: String,
        /** How long the pre-signed websocket URL stays valid, in seconds: connect before that. */
        val expiresInSeconds: Int
    )

    /**
     * Raised when Pinch cannot be reached or answers something unexpected: the call keeps running,
     * translation is simply not applied.
     */
    class PinchException(message: String) : Exception(message)

    /**
     * Opens a session: `GET /v1/session` with the API key as a bearer token, answering the
     * websocket URL to connect to. Every session parameter goes into the query string.
     */
    @WorkerThread
    fun requestSession(params: SessionParams): SessionInfo {
        if (apiKey.isBlank()) throw PinchException("API key is not configured")
        if (params.sourceLanguage.isBlank()) throw PinchException("Source language is not configured")
        if (params.targetLanguage.isBlank()) throw PinchException("Target language is not configured")

        val url = buildSessionUrl(params)
        Log.i("$TAG Requesting a session on [$url]")
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = (CONNECT_TIMEOUT_S * 1000).toInt()
                readTimeout = (CONNECT_TIMEOUT_S * 1000).toInt()
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            val body = if (code in 200..299) {
                BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { it.readText() }
            } else {
                val error = connection.errorStream?.let {
                    BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { reader -> reader.readText() }
                }.orEmpty()
                throw PinchException("Session request failed with HTTP $code: $error")
            }

            val json = JSONObject(body)
            val wsUrl = json.optString("ws_url", "")
            if (wsUrl.isBlank()) throw PinchException("Session answer has no ws_url: $body")
            val sessionId = json.optString("session_id", "")
            val expiresIn = json.optInt("expires_in", 0)
            Log.i("$TAG Session [$sessionId] opened (socket URL valid ${expiresIn}s), websocket is [$wsUrl]")
            return SessionInfo(wsUrl, sessionId, expiresIn)
        } catch (exception: PinchException) {
            throw exception
        } catch (exception: Exception) {
            throw PinchException("Session request failed: ${exception.message}")
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Session parameters are query parameters of `GET /v1/session`, not a websocket message.
     *
     * `audioOutputEnabled=true` asks for translated speech and not only transcripts, `voiceId` is
     * optional (the server then picks a default voice for `voiceType`), `languageHints` is only read
     * with `sourceLanguage=auto`.
     */
    private fun buildSessionUrl(params: SessionParams): String {
        val base = sessionUrl.toHttpUrlOrNull()
            ?: throw PinchException("Session URL [$sessionUrl] is not a valid URL")
        val builder = base.newBuilder()
        builder.addQueryParameter("sourceLanguage", params.sourceLanguage)
        builder.addQueryParameter("targetLanguage", params.targetLanguage)
        builder.addQueryParameter("audioOutputEnabled", "true")
        builder.addQueryParameter("modelName", MODEL_NAME)
        builder.addQueryParameter("finalizeMode", FINALIZE_MODE)
        if (params.voiceId.isNotBlank()) builder.addQueryParameter("voiceId", params.voiceId)
        if (params.languageHints.isNotBlank()) builder.addQueryParameter("languageHints", params.languageHints)
        if (params.context.isNotBlank()) builder.addQueryParameter("context", params.context)
        return builder.build().toString()
    }

    interface Listener {
        /** The server accepted the session and the `ready` frame arrived: audio can be sent. */
        fun onReady()

        /** Translated audio: 32 bit floats, little endian, [OUTPUT_SAMPLE_RATE] Hz, mono. */
        fun onTranslatedAudio(pcmFloat: ByteArray)

        /** Transcript of one direction, [translated] telling which one, for the logs. */
        fun onTranscript(translated: Boolean, text: String)

        /** Informational server message that is neither audio nor a transcript. */
        fun onServerMessage(text: String)

        /** The session cannot go on: rejected parameters, protocol error or network failure. */
        fun onError(message: String)

        /** The session is over: the caller must stop feeding it. */
        fun onClosed(reason: String)
    }

    /**
     * A websocket carrying one direction of the translation. One instance is used for the outgoing
     * audio (my voice) and another one for the incoming audio (the other party).
     */
    inner class Connection(
        private val session: SessionInfo,
        private val listener: Listener
    ) {
        private val client = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
            .pingInterval(PING_INTERVAL_S, TimeUnit.SECONDS)
            .build()

        private val outgoing = LinkedBlockingQueue<ByteArray>(MAX_QUEUED_FRAMES)

        @Volatile private var socket: WebSocket? = null

        @Volatile private var isReady = false

        @Volatile private var closed = false

        /** Audio produced before the `ready` frame, which must not be sent to Pinch. */
        private var droppedBeforeReady = 0

        /** Audio dropped because the socket could not keep up with the microphone. */
        private var droppedWhileSending = 0

        private var senderThread: Thread? = null

        /**
         * True once the server confirmed the session: before that Pinch refuses audio, so the caller
         * must keep the untranslated audio flowing instead of sending nothing.
         */
        val isServerReady: Boolean get() = isReady

        fun connect() {
            Log.i(
                "$TAG Opening the websocket of session [${session.sessionId}] " +
                    "(URL valid ${session.expiresInSeconds}s)"
            )
            val request = Request.Builder().url(session.wsUrl).build()
            socket = client.newWebSocket(
                request,
                object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    // Nothing is sent here: Pinch answers an error to any audio sent before its
                    // {"type":"ready"} frame, everything else is buffered by sendAudio().
                    Log.i("$TAG Websocket opened, waiting for the ready frame")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleServerMessage(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    listener.onTranslatedAudio(bytes.toByteArray())
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.e("$TAG Websocket failure: ${t.message}")
                    markClosed("failure: ${t.message}")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    Log.i("$TAG Websocket closed ($code): $reason")
                    markClosed("closed: $reason")
                }
            }
            )

            senderThread = Thread({
                try {
                    while (!closed) {
                        val frame = outgoing.poll(1, TimeUnit.SECONDS) ?: continue
                        val webSocket = socket ?: continue
                        if (!webSocket.send(frame.toByteString())) {
                            markClosed("the websocket refused audio (queue full?)")
                            break
                        }
                    }
                } catch (exception: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }, "Pinch sender").apply {
                isDaemon = true
                start()
            }
        }

        /**
         * Dispatches a JSON frame. `ready` unlocks the audio, `error` is always terminal (Pinch
         * closes the socket right after), transcripts are reported and anything else is logged.
         */
        private fun handleServerMessage(text: String) {
            val json = try {
                JSONObject(text)
            } catch (exception: Exception) {
                listener.onServerMessage(text)
                return
            }
            when (json.optString(FIELD_TYPE)) {
                MESSAGE_TYPE_READY -> {
                    isReady = true
                    if (droppedBeforeReady > 0) {
                        Log.w(
                            "$TAG Session [${session.sessionId}] dropped $droppedBeforeReady bytes " +
                                "produced before the ready frame"
                        )
                    }
                    Log.i("$TAG Session [${session.sessionId}] is ready")
                    listener.onReady()
                }
                MESSAGE_TYPE_ERROR -> {
                    val message = json.optString(FIELD_ERROR, text)
                    Log.e("$TAG Session [${session.sessionId}] error: $message")
                    listener.onError(message)
                    markClosed("error: $message")
                }
                MESSAGE_TYPE_ORIGINAL_TRANSCRIPT -> {
                    if (json.optBoolean(FIELD_IS_FINAL, false)) {
                        listener.onTranscript(false, json.optString(FIELD_TEXT))
                    } else {
                        listener.onServerMessage(text)
                    }
                }
                MESSAGE_TYPE_TRANSLATED_TRANSCRIPT -> {
                    if (json.optBoolean(FIELD_IS_FINAL, true)) {
                        listener.onTranscript(true, json.optString(FIELD_TEXT))
                    } else {
                        listener.onServerMessage(text)
                    }
                }
                else -> listener.onServerMessage(text)
            }
        }

        /** Queues one frame of PCM 16 bit / [INPUT_SAMPLE_RATE] Hz / mono. */
        fun sendAudio(pcm: ByteArray) {
            if (closed) return
            if (!isReady) {
                droppedBeforeReady += pcm.size
                return
            }
            if (outgoing.offer(pcm)) return

            // The socket is slower than the microphone: the oldest frame is dropped, because late
            // live audio is worthless, and the queue never grows without bound.
            outgoing.poll()
            outgoing.offer(pcm)
            droppedWhileSending++
            if (droppedWhileSending == 1 || droppedWhileSending % 50 == 0) {
                Log.w(
                    "$TAG Session [${session.sessionId}] is behind, dropped " +
                        "$droppedWhileSending audio frames"
                )
            }
        }

        /**
         * Ends the current utterance, so Pinch translates what has been said so far instead of
         * waiting for more: used when the call ends, to flush the sentence being spoken.
         */
        private fun sendFinalize() {
            if (closed || !isReady) return
            socket?.send(FINALIZE_PAYLOAD)
        }

        fun close() {
            if (closed) return
            // Flush the sentence being spoken, then hang up properly (1000 = normal closure).
            sendFinalize()
            markClosed("closed locally")
        }

        private fun markClosed(reason: String) {
            if (closed) return
            closed = true
            isReady = false
            senderThread?.interrupt()
            senderThread = null
            socket?.close(1000, null)
            socket = null
            client.dispatcher.executorService.shutdown()
            listener.onClosed(reason)
        }
    }
}
