package org.linphone.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the regression that killed the app in the admin "Share" dialog: the SDK QR generator
 * (`Factory.createQrcode`) encodes with `ZXing::CharacterSet::Unknown` and zxing-cpp aborts the
 * process on any character above 0xFF, so Cyrillic (or just the "→" of the share text) crashed it.
 */
class QrCodeUtilsTest {
    private companion object {
        /** Same shape as the admin share message, including Cyrillic, arrows and the em dash. */
        const val SHARE_TEXT = "Установите: https://example.com/app-release.apk\n\n" +
            "Данные для регистрации:\nЛогин: 102@solsip.com\nПароль: P7g-Lm4Q\nДомен: solsip.com\n\n" +
            "Остальные параметры оставьте по умолчанию.\n\n" +
            "Пароль можно будет потом сменить: «Настройки аккаунта → Расширенные настройки → " +
            "Сменить пароль»."

        const val BLACK_PIXEL = -0x1000000
        const val WHITE_PIXEL = -0x1

        const val SIZE_PX = 660
    }

    @Test
    fun cyrillicShareTextIsEncoded() {
        val code = QrCodeUtils.encode(SHARE_TEXT, SIZE_PX)

        assertNotNull("QR code must be generated for the Cyrillic share text", code)
        assertEquals(SIZE_PX, code!!.width)
        assertEquals(SIZE_PX, code.height)
        assertEquals(SIZE_PX * SIZE_PX, code.pixels.size)
        assertTrue("QR code must contain black modules", code.pixels.any { it == BLACK_PIXEL })
        assertTrue("QR code must contain white modules", code.pixels.any { it == WHITE_PIXEL })
    }

    @Test
    fun emptyTextIsRejected() {
        assertNull(QrCodeUtils.encode("", SIZE_PX))
    }

    @Test
    fun payloadTooLongForAnyQrVersionIsRejected() {
        // Lowercase letters force the byte mode (alphanumeric would fit more); the QR version 40
        // capacity is ~2331 bytes with the medium ECC level, so 3000 bytes cannot be encoded.
        assertNull(QrCodeUtils.encode("a".repeat(3000), SIZE_PX))
    }
}
