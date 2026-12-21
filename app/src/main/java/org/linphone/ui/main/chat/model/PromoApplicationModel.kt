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
package org.linphone.ui.main.chat.model

import org.linphone.ui.main.promo.viewmodel.PromoFormState

/** Модель для отображения заявки на размещение в чате */
data class PromoApplicationModel(
    val contact: String,
    val country: String,
    val region: String,
    val city: String,
    val period: String,
    val alpha: Float,
    val formState: PromoFormState
) {
    companion object {
        /** Проверить текст и создать PromoApplicationModel если это JSON-заявка */
        fun fromText(text: String): PromoApplicationModel? {
            if (!text.contains("\"type\":\"promo_application\"") &&
                !text.contains("\"type\": \"promo_application\"")
            ) {
                return null
            }

            return try {
                val json = org.json.JSONObject(text)
                val contact = json.optString("contact", "")
                val country = json.optString("country", "")
                val region = json.optString("region", "")
                val city = json.optString("city", "")
                val from = json.optString("from", "")
                val to = json.optString("to", "")
                val alpha = json.optDouble("alpha", 0.25).toFloat()

                val period = if (from.isNotEmpty() && to.isNotEmpty()) {
                    "$from – $to"
                } else if (from.isNotEmpty()) {
                    "от $from"
                } else if (to.isNotEmpty()) {
                    "до $to"
                } else {
                    ""
                }

                // Читаем snake_case ключи (как генерирует PromoViewModel.buildApplicationMessage)
                val regionCode = json.optString("region_code", json.optString("region_code", ""))
                val cityId = json.optString("city_id", json.optString("city_id", ""))
                
                PromoApplicationModel(
                    contact = contact,
                    country = country,
                    region = region,
                    city = city,
                    period = period,
                    alpha = alpha,
                    formState = PromoFormState(
                        contact = contact,
                        country = country,
                        regionCode = regionCode,
                        region = region,
                        cityId = cityId,
                        city = city,
                        from = from,
                        to = to,
                        alpha = alpha,
                        previewLightPortraitUrl = json.optString("preview_light_portrait_url", json.optString("previewLightPortraitUrl", "")),
                        previewLightLandscapeUrl = json.optString("preview_light_landscape_url", json.optString("previewLightLandscapeUrl", "")),
                        previewLightAlpha = json.optDouble("preview_light_alpha", json.optDouble("previewLightAlpha", 0.25)).toFloat(),
                        previewLightColor = json.optString("preview_light_color", json.optString("previewLightColor", "#808080")),
                        previewDarkPortraitUrl = json.optString("preview_dark_portrait_url", json.optString("previewDarkPortraitUrl", "")),
                        previewDarkLandscapeUrl = json.optString("preview_dark_landscape_url", json.optString("previewDarkLandscapeUrl", "")),
                        previewDarkAlpha = json.optDouble("preview_dark_alpha", json.optDouble("previewDarkAlpha", 0.25)).toFloat(),
                        previewDarkColor = json.optString("preview_dark_color", json.optString("previewDarkColor", "#808080")),
                        externalUrl = json.optString("external_url", json.optString("externalUrl", "")),
                        emojiButtonText = json.optString("emoji_button_text", json.optString("emojiButtonText", "🎞️")),
                        emojiSizeSp = json.optInt("emoji_size_sp", json.optInt("emojiSizeSp", 45)),
                        emojiMirrored = json.optBoolean("emoji_mirrored", json.optBoolean("emojiMirrored", false)),
                        emojiHorizontalOffset = json.optInt("emoji_horizontal_offset", json.optInt("emojiHorizontalOffset", 0)),
                        postalCode = json.optString("postal_code", json.optString("postalCode", ""))
                    )
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}
