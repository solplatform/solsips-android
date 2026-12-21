/*
 * SIP Supported tags on REGISTER (RFC 5627 GRUU for FlexisipChat device identity).
 */
package org.linphone.core

object SupportedTagsDefaults {
    private val REQUIRED_TAGS = arrayOf("outbound", "gruu")

    /** lpconfig stores comma-separated tags in one entry; strip any stray line endings. */
    private fun normalizeTag(raw: String): String {
        return raw.trim().trim('\r', '\n')
    }

    private fun existingTags(params: AccountParams): Set<String> {
        val tags = mutableSetOf<String>()
        for (entry in params.supportedTagsList.orEmpty()) {
            for (part in entry.split(',')) {
                val tag = normalizeTag(part)
                if (tag.isNotEmpty()) {
                    tags.add(tag.lowercase())
                }
            }
        }
        return tags
    }

    private fun setSupportedTags(params: AccountParams, tags: Array<String>): Boolean {
        val setter = params.javaClass.methods.firstOrNull { method ->
            method.name == "setSupportedTagsList" && method.parameterTypes.size == 1
        } ?: return false
        setter.invoke(params, tags)
        return true
    }

    /** Ensures outbound + gruu are advertised; returns true if params were updated. */
    fun applyIfMissing(params: AccountParams): Boolean {
        val normalized = existingTags(params)
        val missing = REQUIRED_TAGS.filter { !normalized.contains(it) }
        if (missing.isEmpty()) return false

        val updated = params.supportedTagsList.orEmpty()
            .flatMap { it.split(',') }
            .map { normalizeTag(it) }
            .filter { it.isNotEmpty() }
            .toMutableList()
        for (tag in missing) {
            if (!updated.any { it.equals(tag, ignoreCase = true) }) {
                updated.add(tag)
            }
        }
        return setSupportedTags(params, updated.toTypedArray())
    }
}
