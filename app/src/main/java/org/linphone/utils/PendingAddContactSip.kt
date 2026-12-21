package org.linphone.utils

/**
 * Pending "add to contacts" request coming from a notification action.
 * ContactsListFragment consumes it when it becomes visible and opens the
 * new-contact form prefilled with the SIP/phone address.
 */
object PendingAddContactSip {
    @Volatile
    var remoteSip: String? = null

    @Synchronized
    fun take(): String? {
        val value = remoteSip
        remoteSip = null
        return value
    }
}
