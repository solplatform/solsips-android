package org.linphone.utils

/**
 * Pending "add to contacts" request coming from a vCard (.vcf) file opened in the file viewer.
 * ContactsListFragment consumes it when it becomes visible and opens the new-contact form
 * prefilled with the content of that file.
 */
object PendingAddContactVcard {
    @Volatile
    var vcardFilePath: String? = null

    @Synchronized
    fun take(): String? {
        val value = vcardFilePath
        vcardFilePath = null
        return value
    }
}
