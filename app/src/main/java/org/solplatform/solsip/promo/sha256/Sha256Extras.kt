package org.solplatform.solsip.promo.sha256

import coil3.Extras
import coil3.getExtra
import coil3.request.ImageRequest
import coil3.request.Options

/**
 * Ключ для передачи ожидаемого SHA256 через extras Coil3.
 */
val ExpectedSha256Key = Extras.Key<String?>(default = null)

/**
 * Расширение для Builder: установка ожидаемого SHA256.
 */
fun ImageRequest.Builder.expectedSha256(sha: String?) = apply {
    extras[ExpectedSha256Key] = sha
}

/**
 * Расширение для ImageRequest: получение ожидаемого SHA256.
 */
val ImageRequest.expectedSha256: String?
    get() = getExtra(ExpectedSha256Key)

/**
 * Расширение для Options: получение ожидаемого SHA256.
 */
val Options.expectedSha256: String?
    get() = getExtra(ExpectedSha256Key)
