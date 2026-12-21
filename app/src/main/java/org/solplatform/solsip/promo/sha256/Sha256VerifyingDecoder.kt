package org.solplatform.solsip.promo.sha256

import android.util.Log
import coil3.ImageLoader
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import okio.Buffer
import java.security.MessageDigest

/**
 * Coil3 Decoder, который проверяет SHA256 исходных байтов изображения
 * перед его декодированием.
 */
class Sha256VerifyingDecoder(
    private val result: SourceFetchResult,
    private val options: Options,
    private val imageLoader: ImageLoader
) : Decoder {

    companion object {
        private const val TAG = "[Sha256Decoder]"
        // ThreadLocal для защиты от рекурсии при создании внутреннего decoder
        private val isVerifying = ThreadLocal<Boolean>()
    }

    override suspend fun decode(): DecodeResult? {
        val expected = options.expectedSha256
            ?: throw IllegalStateException("expectedSha256 is required (strict mode)")

        if (expected.isBlank()) {
            throw IllegalStateException("expectedSha256 is empty — strict mode requires hash")
        }

        // Читаем исходные байты файла до декодирования
        // result.source.file() — это Uri?, используем toString() для получения пути
        val bytes = runCatching {
            val fileUri = result.source.file()
            if (fileUri != null) {
                val path = fileUri.toString()
                java.io.File(path).readBytes()
            } else {
                byteArrayOf()
            }
        }.getOrNull() ?: byteArrayOf()

        // Если файл пустой — пробуем прочитать из source
        if (bytes.isEmpty()) {
            Log.w(TAG, "File is empty, trying to read from source")
        }

        Log.d(TAG, "Read ${bytes.size} bytes from image source")

        val actual = bytes.sha256Hex()

        if (!actual.equals(expected, ignoreCase = true)) {
            Log.e(TAG, "SHA256 MISMATCH! expected=${expected.take(16)}… actual=${actual.take(16)} (read ${bytes.size} bytes)")
            throw IllegalStateException("SHA256 mismatch: expected=${expected.take(16)}… actual=${actual.take(16)}…")
        }

        Log.i(TAG, "SHA256 verified: ${actual.take(16)}… (${bytes.size} bytes)")

        // Устанавливаем флаг, чтобы Factory не создала ещё один Sha256VerifyingDecoder
        isVerifying.set(true)
        try {
            val newSource = ImageSource(
                source = Buffer().apply { write(bytes) },
                fileSystem = result.source.fileSystem,
                metadata = result.source.metadata
            )
            val newResult = SourceFetchResult(
                source = newSource,
                mimeType = result.mimeType,
                dataSource = result.dataSource
            )

            val decoderResult = imageLoader.components.newDecoder(newResult, options, imageLoader)
            if (decoderResult == null) return null
            val (decoder, _) = decoderResult
            return decoder.decode()
        } finally {
            isVerifying.remove()
        }
    }

    /**
     * Фабрика для регистрации в Coil3 ImageLoader.
     * Возвращает decoder только если передан expectedSha256.
     * Пропускает вызов, если это уже внутренний вызов (защита от рекурсии).
     */
    class Factory : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader
        ): Decoder? {
            // Если это уже внутренний вызов — пропускаем, чтобы не было рекурсии
            if (isVerifying.get() == true) {
                return null
            }
            return if (options.expectedSha256 != null && options.expectedSha256!!.isNotBlank()) {
                Sha256VerifyingDecoder(result, options, imageLoader)
            } else {
                null
            }
        }
    }
}

/**
 * Утилита для вычисления SHA256 из ByteArray.
 */
fun ByteArray.sha256Hex(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val hash = digest.digest(this)
    return hash.joinToString("") { "%02x".format(it) }
}
