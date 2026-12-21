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
package org.linphone.pinch

import androidx.annotation.WorkerThread
import org.json.JSONObject
import org.linphone.core.tools.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Voice library of Pinch, taken from `GET /v1/voices`
 * (https://startpinch.com/docs/api-reference#voices): every voice has a numeric id, a name and a
 * gender, and the list needs no authentication.
 *
 * The ids are what the session parameter `voiceId` expects ([PinchClient.SessionParams]): [AUTO] asks
 * Pinch to match the voice of each speaker and [DEFAULT] leaves the choice to the server. The
 * catalogue is read once per application run and kept in memory, so reopening the settings does not
 * call the network again.
 */
object PinchVoices {
    private const val TAG = "[Pinch Voices]"

    private const val DEFAULT_URL = "https://ws.startpinch.com/v1/voices"

    private const val FIELD_VOICES = "voices"
    private const val FIELD_ID = "id"
    private const val FIELD_NAME = "name"
    private const val FIELD_GENDER = "gender"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    /** `voiceId=auto`: Pinch matches every speaker with the voice of the library that sounds like them. */
    const val AUTO = "auto"

    /** No `voiceId` at all: Pinch picks the default voice of its `voiceType` (male by default). */
    const val DEFAULT = ""

    data class Voice(val id: String, val name: String, val gender: String) {
        /** Label shown in the settings: the id stays visible, it is what the API takes. */
        val label: String get() = "$id · $name ($gender)"
    }

    @Volatile
    private var cached: List<Voice>? = null

    /** The catalogue read during this run, or null when it has not been read yet. */
    fun cachedOrNull(): List<Voice>? = cached

    /**
     * Reads the voice library. Throws [PinchClient.PinchException] when Pinch cannot be reached or
     * answers something unexpected: the caller shows that, the list is never made up.
     */
    @WorkerThread
    fun fetch(url: String = DEFAULT_URL): List<Voice> {
        Log.i("$TAG Reading the voice catalogue on [$url]")
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                val error = connection.errorStream?.let {
                    BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { reader -> reader.readText() }
                }.orEmpty()
                throw PinchClient.PinchException("Voice catalogue request failed with HTTP $code: $error")
            }
            val body = BufferedReader(
                InputStreamReader(connection.inputStream, Charsets.UTF_8)
            ).use { reader -> reader.readText() }

            val array = JSONObject(body).optJSONArray(FIELD_VOICES)
                ?: throw PinchClient.PinchException("Voice catalogue answer has no voices: $body")
            val voices = ArrayList<Voice>(array.length())
            for (index in 0 until array.length()) {
                val voice = array.optJSONObject(index) ?: continue
                val id = voice.optString(FIELD_ID, "")
                if (id.isBlank()) {
                    Log.w("$TAG Voice #$index of the catalogue has no id, it is skipped")
                    continue
                }
                voices.add(
                    Voice(
                        id = id,
                        name = voice.optString(FIELD_NAME, id),
                        gender = voice.optString(FIELD_GENDER, "")
                    )
                )
            }
            if (voices.isEmpty()) {
                throw PinchClient.PinchException("Voice catalogue is empty: $body")
            }

            Log.i("$TAG Voice catalogue read: ${voices.size} voices, first is [${voices.first().label}]")
            cached = voices
            return voices
        } catch (exception: PinchClient.PinchException) {
            throw exception
        } catch (exception: Exception) {
            throw PinchClient.PinchException("Voice catalogue request failed: ${exception.message}")
        } finally {
            connection?.disconnect()
        }
    }
}
