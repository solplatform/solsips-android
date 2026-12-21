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

/**
 * Languages the Pinch real time API can turn into speech, taken from the "Voice output" column of
 * https://startpinch.com/docs/supported-languages.
 *
 * Only these can be used as a `targetLanguage` with `audioOutputEnabled=true`: the two text only
 * languages (Filipino and Cantonese) make the session answer an error frame instead of speech, so
 * they are deliberately not offered in the settings.
 *
 * [AUTO] is only valid as a source language and requires the relay-2 model, which
 * [PinchClient.MODEL_NAME] always asks for.
 */
object PinchLanguages {
    const val AUTO = "auto"

    data class Language(val code: String, val englishName: String) {
        /** Label shown in the settings: the code stays visible, it is what support needs. */
        val label: String get() = "$englishName ($code)"
    }

    val VOICE_OUTPUT: List<Language> = listOf(
        Language("ar", "Arabic"),
        Language("cs", "Czech"),
        Language("da", "Danish"),
        Language("de", "German"),
        Language("el", "Greek"),
        Language("en", "English"),
        Language("es", "Spanish"),
        Language("fa", "Persian (Farsi)"),
        Language("fi", "Finnish"),
        Language("fr", "French"),
        Language("hi", "Hindi"),
        Language("hu", "Hungarian"),
        Language("id", "Indonesian"),
        Language("it", "Italian"),
        Language("ja", "Japanese"),
        Language("ko", "Korean"),
        Language("mk", "Macedonian"),
        Language("ms", "Malay"),
        Language("nl", "Dutch"),
        Language("pl", "Polish"),
        Language("pt", "Portuguese"),
        Language("ro", "Romanian"),
        Language("ru", "Russian"),
        Language("sv", "Swedish"),
        Language("th", "Thai"),
        Language("tr", "Turkish"),
        Language("vi", "Vietnamese"),
        Language("zh", "Chinese (Mandarin)")
    )

    val CODES: List<String> = VOICE_OUTPUT.map { it.code }

    fun isVoiceOutput(code: String): Boolean = code in CODES

    fun labelOf(code: String): String = VOICE_OUTPUT.firstOrNull { it.code == code }?.label ?: code
}
