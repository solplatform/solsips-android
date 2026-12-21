package org.linphone.utils

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.annotation.AnyThread
import java.io.File
import org.linphone.core.tools.Log

/**
 * Helper for the PHOTO property of the vCards (".vcf" files) received in a chat.
 *
 * The vCard itself is parsed by the Core (`Core.createVcardFromText`), this object only deals with
 * the picture: the PHOTO value is either a local file path (vCards produced by this client) or a
 * base64 payload (picture embedded in the vCard, what other clients usually send), so it has to be
 * turned into a file that can be displayed.
 */
object VCardUtils {
    private const val TAG = "[vCard Utils]"

    private const val CACHE_FILE_NAME = "vcard_picture"

    /** Pictures smaller than that are never valid base64 embeds, prevents decoding random values. */
    private const val MIN_BASE64_LENGTH = 128

    private val BASE64_REGEX = Regex("^[A-Za-z0-9+/]+={0,2}$")

    /**
     * Returns the path of a local file holding the picture of [photo], or null when there is no
     * usable picture (no picture at all, file of the sender's device, non picture payload...).
     */
    @AnyThread
    fun resolvePhotoPath(photo: String?): String? {
        if (photo.isNullOrEmpty()) return null

        val localPath = when {
            photo.startsWith("file://") -> photo.substring("file://".length)
            photo.startsWith("file:") -> photo.substring("file:".length)
            photo.startsWith("/") -> photo
            else -> null
        }
        if (localPath != null) {
            if (File(localPath).exists()) {
                Log.i("$TAG vCard picture is the local file [$localPath]")
                return localPath
            }
            Log.w("$TAG vCard picture file [$localPath] doesn't exist on this device, ignoring it")
            return null
        }

        return extractBase64Photo(photo)
    }

    @AnyThread
    private fun extractBase64Photo(photo: String): String? {
        val payload = if (photo.startsWith("data:")) {
            if (!photo.contains(";base64,")) {
                Log.w("$TAG vCard picture data URI isn't base64 encoded, ignoring it")
                return null
            }
            photo.substringAfter(";base64,")
        } else {
            photo
        }

        val base64 = payload.filterNot { it.isWhitespace() }
        if (base64.length < MIN_BASE64_LENGTH || !base64.matches(BASE64_REGEX)) {
            Log.w("$TAG vCard picture value isn't a base64 picture, ignoring it")
            return null
        }

        val bytes = try {
            Base64.decode(base64, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            Log.e("$TAG Failed to decode the base64 vCard picture: $e")
            return null
        }

        val extension = pictureExtension(bytes)
        if (extension == null) {
            Log.w("$TAG vCard picture payload isn't a supported picture, ignoring it")
            return null
        }

        val file = FileUtils.getFileStorageCacheDir(
            "$CACHE_FILE_NAME.$extension",
            overrideExisting = true
        )
        return try {
            file.writeBytes(bytes)
            Log.i("$TAG vCard picture has been extracted to [${file.absolutePath}]")
            file.absolutePath
        } catch (e: Exception) {
            Log.e("$TAG Failed to write vCard picture into [${file.absolutePath}]: $e")
            null
        }
    }

    /** Detects the picture type from its header, null when the payload isn't a readable picture. */
    @AnyThread
    private fun pictureExtension(bytes: ByteArray): String? {
        val options = BitmapFactory.Options()
        options.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null

        return when (options.outMimeType) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
    }
}
