package org.linphone.utils

import android.graphics.Bitmap
import androidx.annotation.AnyThread
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.linphone.core.tools.Log

/**
 * Renders a text as a QR code image (pure Java ZXing, UTF-8 payload).
 *
 * **Not** using `Factory.createQrcode()` from the SDK on purpose: it encodes with
 * `ZXing::CharacterSet::Unknown`, and zxing-cpp throws `std::invalid_argument("Unexpected charcode")`
 * for every character above 0xFF (`TextEncoder::GetBytes`). That exception crosses JNI, is never
 * caught and aborts the process — reproduced on the device (SIGABRT) with the Cyrillic text of the
 * admin "Share" dialog. The Java encoder below writes the payload as UTF-8 and handles any script.
 */
object QrCodeUtils {
    private const val TAG = "[QR Code Utils]"

    /** Quiet zone around the code, in modules: 4 is the QR standard. */
    private const val MARGIN_MODULES = 4

    /** Opaque black / white pixels as signed Ints. */
    private const val BLACK_PIXEL = -0x1000000
    private const val WHITE_PIXEL = -0x1

    /** Middle level: enough redundancy for a screen-to-camera scan without bloating the code. */
    private val ERROR_CORRECTION = ErrorCorrectionLevel.M

    /** Encoded QR code: [pixels] holds [width] * [height] ARGB values, row by row. */
    class EncodedQrCode(val width: Int, val height: Int, val pixels: IntArray)

    /**
     * Returns a bitmap holding [text] as a QR code (exactly [sizePx] pixels when the payload fits),
     * or null when it can't be generated (empty text, payload too long): the caller must tell the
     * user instead of showing an empty image.
     */
    @AnyThread
    fun generate(text: String, sizePx: Int): Bitmap? {
        val code = encode(text, sizePx)
        if (code == null) {
            Log.e(
                "$TAG Failed to generate a [$sizePx] px QR code for [${text.length}] characters"
            )
            return null
        }
        Log.i(
            "$TAG QR code of [${code.width} x ${code.height}] pixels generated for " +
                "[${text.length}] characters"
        )
        return Bitmap.createBitmap(code.pixels, code.width, code.height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Pure encoding step: no Android classes and no logging (the app logger is backed by native
     * code, which isn't available in JVM unit tests), so it can be covered by [QrCodeUtilsTest].
     * Returns null when the payload can't be turned into a QR code.
     */
    @AnyThread
    fun encode(text: String, sizePx: Int): EncodedQrCode? {
        if (text.isEmpty() || sizePx <= 0) {
            return null
        }

        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to MARGIN_MODULES,
            EncodeHintType.ERROR_CORRECTION to ERROR_CORRECTION
        )
        val matrix = try {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        } catch (e: WriterException) {
            return null
        }

        val width = matrix.width
        val height = matrix.height
        if (width <= 0 || height <= 0) {
            return null
        }

        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[y * width + x] = if (matrix.get(x, y)) BLACK_PIXEL else WHITE_PIXEL
            }
        }
        return EncodedQrCode(width, height, pixels)
    }
}
