/*
 * Copyright (c) 2026 XMobile
 *
 * Writes contacts created in the app into the Android system address book
 * (ContactsProvider) under the account chosen by the user — Google, another
 * sync account or "phone only" (no account). This is the explicit opt-in
 * "save to phone contacts" path: the contact then belongs to the OS/account
 * and survives an app uninstall/reinstall.
 *
 * A normal device without Google services still works: RawContacts with no
 * account are stored as phone-local contacts.
 */
package org.linphone.contacts

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.SipAddress
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import androidx.annotation.AnyThread
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import org.linphone.core.tools.Log

object NativeContactsSaver {
    private const val TAG = "[Native Contacts Saver]"

    data class AccountChoice(
        val account: Account,
        val displayName: String
    )

    data class ContactToSave(
        val displayName: String,
        val firstName: String,
        val lastName: String,
        val organization: String,
        val jobTitle: String,
        val phoneNumbers: List<Pair<String, Int>>,
        val sipAddresses: List<String>
    ) {
        fun isEmpty(): Boolean =
            displayName.isBlank() && organization.isBlank() &&
                phoneNumbers.isEmpty() && sipAddresses.isEmpty()
    }

    /**
     * Accounts that are visible to the Contacts provider (Google/Exchange/...).
     * The "phone only" option (no account) is always offered by the UI on top of this list.
     */

    /** Account types known to be able to store contacts (Google accounts share type "com.google"). */
    private val contactCapableAccountTypes = setOf(
        "com.google",
        "com.google.android.exchange",
        "com.android.exchange",
        "com.microsoft.exchange"
    )

    /**
     * Accounts the user can store a contact into: any account already visible to the
     * Contacts provider (Settings table) plus, when GET_ACCOUNTS is granted, Google &
     * Exchange accounts from AccountManager (they can exist before the provider ever
     * created a sync-settings row). "Phone only" (no account) is offered by the UI.
     */
    fun queryAccountChoices(context: Context): List<AccountChoice> {
        val byKey = linkedMapOf<String, AccountChoice>()

        fun addIfAbsent(account: Account) {
            val key = "${account.type}:${account.name}"
            if (byKey.containsKey(key)) return
            byKey[key] = AccountChoice(account, accountDisplayName(account.name, account.type))
        }

        // 1) Accounts already known to the Contacts provider.
        runCatching {
            context.contentResolver.query(
                ContactsContract.Settings.CONTENT_URI,
                arrayOf(
                    ContactsContract.Settings.ACCOUNT_TYPE,
                    ContactsContract.Settings.ACCOUNT_NAME
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val typeColumn = cursor.getColumnIndex(ContactsContract.Settings.ACCOUNT_TYPE)
                val nameColumn = cursor.getColumnIndex(ContactsContract.Settings.ACCOUNT_NAME)
                while (cursor.moveToNext()) {
                    val type = if (typeColumn >= 0) cursor.getString(typeColumn) else null
                    val name = if (nameColumn >= 0) cursor.getString(nameColumn) else null
                    if (!type.isNullOrEmpty() && !name.isNullOrEmpty()) {
                        addIfAbsent(Account(name, type))
                    }
                }
            }
        }.onFailure {
            Log.w("$TAG Failed to list accounts from Contacts provider: $it")
        }

        // 2) Google/Exchange accounts via AccountManager (needs GET_ACCOUNTS granted at
        // runtime). This is what makes every active Google account appear on the device.
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.GET_ACCOUNTS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                val manager = AccountManager.get(context)
                for (account in manager.accounts) {
                    if (account.type in contactCapableAccountTypes) {
                        addIfAbsent(account)
                    }
                }
            }.onFailure {
                Log.w("$TAG Failed to list accounts via AccountManager: $it")
            }
        }

        Log.i("$TAG Found ${byKey.size} account(s) to save a contact into")
        return byKey.values.toList()
    }

    private fun accountDisplayName(name: String, type: String): String = when {
        type == "com.google" -> name
        type == "com.google.android.exchange" && name.isNotEmpty() -> "$name (Exchange)"
        name.isNotEmpty() -> "$name ($type)"
        else -> type
    }

    @AnyThread
    fun phoneTypeForLabel(label: String?): Int {
        val normalized = label.orEmpty().trim().lowercase()
        return when {
            normalized.contains("mobile") || normalized.contains("cell") || normalized.contains("work,cell") ->
                Phone.TYPE_MOBILE
            normalized.contains("home") -> Phone.TYPE_HOME
            normalized.contains("work") -> Phone.TYPE_WORK
            normalized.contains("main") -> Phone.TYPE_MAIN
            normalized.contains("fax") -> Phone.TYPE_FAX_WORK
            else -> Phone.TYPE_OTHER
        }
    }

    private fun cleanSipAddress(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // Strip transport/parameters & surrounding < >, keep the sip: scheme.
        val withoutParams = trimmed.substringBefore(';').removeSurrounding("<", ">").trim()
        return when {
            withoutParams.startsWith("sip:", ignoreCase = true) ||
                withoutParams.startsWith("sips:", ignoreCase = true) -> withoutParams
            else -> "sip:$withoutParams"
        }
    }

    private fun dataRows(data: ContactToSave): List<ContentValues> {
        val rows = arrayListOf<ContentValues>()

        if (data.firstName.isNotBlank() || data.lastName.isNotBlank() || data.displayName.isNotBlank()) {
            val values = ContentValues()
            values.put(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
            values.put(StructuredName.GIVEN_NAME, data.firstName.ifBlank { null })
            values.put(StructuredName.FAMILY_NAME, data.lastName.ifBlank { null })
            values.put(StructuredName.DISPLAY_NAME, data.displayName.ifBlank { null })
            rows.add(values)
        }

        if (data.organization.isNotBlank() || data.jobTitle.isNotBlank()) {
            val values = ContentValues()
            values.put(ContactsContract.Data.MIMETYPE, Organization.CONTENT_ITEM_TYPE)
            values.put(Organization.COMPANY, data.organization.ifBlank { null })
            values.put(Organization.TITLE, data.jobTitle.ifBlank { null })
            rows.add(values)
        }

        for ((number, type) in data.phoneNumbers) {
            val values = ContentValues()
            values.put(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
            values.put(Phone.NUMBER, number)
            values.put(Phone.TYPE, type)
            rows.add(values)
        }

        for (rawSip in data.sipAddresses) {
            val sip = cleanSipAddress(rawSip) ?: continue
            val values = ContentValues()
            values.put(ContactsContract.Data.MIMETYPE, SipAddress.CONTENT_ITEM_TYPE)
            values.put(SipAddress.DATA, sip)
            rows.add(values)
        }

        return rows
    }

    /** Label of an account as shown in the picker (used to display where an existing contact is stored). */
    @AnyThread
    fun accountLabel(account: Account): String = accountDisplayName(account.name, account.type)

    /**
     * Inserts [data] as a new raw contact in the system address book under [account]
     * (or as a phone-local contact when [account] is null). Returns true on success.
     * Must be called off the main thread.
     */
    @WorkerThread
    fun insertContact(context: Context, account: Account?, data: ContactToSave): Boolean {
        if (data.isEmpty()) {
            Log.w("$TAG Nothing to save into the native address book")
            return false
        }
        return try {
            val rows = dataRows(data)
            if (rows.isEmpty()) {
                Log.w("$TAG No contact fields to store")
                return false
            }

            val operations = arrayListOf<ContentProviderOperation>()

            val rawContactValues = ContentValues()
            if (account != null) {
                rawContactValues.put(ContactsContract.RawContacts.ACCOUNT_TYPE, account.type)
                rawContactValues.put(ContactsContract.RawContacts.ACCOUNT_NAME, account.name)
            }
            operations.add(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValues(rawContactValues)
                    .build()
            )

            // Data rows below reference the raw contact inserted above (operation #0).
            val rawContactIndex = 0
            for (row in rows) {
                operations.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactIndex)
                        .withValues(row)
                        .build()
                )
            }

            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
            Log.i("$TAG Contact successfully inserted into the native address book (account=${account?.type ?: "phone only"})")
            true
        } catch (t: Throwable) {
            Log.e("$TAG Failed to insert contact into the native address book: $t")
            false
        }
    }

    /**
     * Finds the raw contact of a contact already stored in the system address book: first by the
     * Android contact id the app knows ([contactId], our `refKey`), then by SIP address / phone
     * number. Returns null when nothing matches, i.e. the contact must be inserted.
     * Must be called off the main thread.
     */
    @WorkerThread
    fun findRawContactId(
        context: Context,
        contactId: String?,
        sipAddresses: List<String>,
        phoneNumbers: List<String>
    ): Long? {
        if (!contactId.isNullOrEmpty()) {
            rawContactIdForContactId(context, contactId)?.let { return it }
        }

        for (sip in sipAddresses) {
            val variants = linkedSetOf<String>()
            variants.add(sip)
            variants.add(sip.removePrefix("sip:").removePrefix("sips:"))
            cleanSipAddress(sip)?.let { variants.add(it) }
            cleanSipAddress(sip)?.removePrefix("sip:")?.removePrefix("sips:")?.let { variants.add(it) }
            for (variant in variants) {
                queryRawContactId(
                    context,
                    "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.DATA1} = ?",
                    arrayOf(SipAddress.CONTENT_ITEM_TYPE, variant)
                )?.let { return it }
            }
        }

        for (number in phoneNumbers) {
            queryRawContactId(
                context,
                "${ContactsContract.Data.MIMETYPE} = ? AND (${ContactsContract.Data.DATA1} = ? OR ${ContactsContract.Data.DATA4} = ?)",
                arrayOf(Phone.CONTENT_ITEM_TYPE, number, number)
            )?.let { return it }
        }

        return null
    }

    /** Account a raw contact belongs to; null means a phone-local contact (no account). */
    @WorkerThread
    fun accountForRawContact(context: Context, rawContactId: Long): Account? {
        return runCatching {
            context.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.RawContacts.ACCOUNT_TYPE,
                    ContactsContract.RawContacts.ACCOUNT_NAME
                ),
                "${ContactsContract.RawContacts._ID} = ?",
                arrayOf(rawContactId.toString()),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val type = cursor.getString(0)
                    val name = cursor.getString(1)
                    if (type != null && name != null) Account(name, type) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    /**
     * Replaces the fields managed by the app (name, organization, phones, SIP addresses) inside an
     * existing raw contact, so saving an edited contact updates the system entry instead of creating
     * a second one. Must be called off the main thread.
     */
    @WorkerThread
    fun updateContact(context: Context, rawContactId: Long, data: ContactToSave): Boolean {
        if (data.isEmpty()) {
            Log.w("$TAG Nothing to save into the native address book")
            return false
        }
        return try {
            val rows = dataRows(data)
            if (rows.isEmpty()) {
                Log.w("$TAG No contact fields to store")
                return false
            }

            val operations = arrayListOf<ContentProviderOperation>()
            operations.add(
                ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(
                        "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} IN (?, ?, ?, ?)",
                        arrayOf(
                            rawContactId.toString(),
                            StructuredName.CONTENT_ITEM_TYPE,
                            Organization.CONTENT_ITEM_TYPE,
                            Phone.CONTENT_ITEM_TYPE,
                            SipAddress.CONTENT_ITEM_TYPE
                        )
                    )
                    .build()
            )
            for (row in rows) {
                operations.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValues(row)
                        .build()
                )
            }

            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
            Log.i("$TAG Native contact [rawContactId=$rawContactId] updated with [${rows.size}] data rows")
            true
        } catch (t: Throwable) {
            Log.e("$TAG Failed to update the native contact [rawContactId=$rawContactId]: $t")
            false
        }
    }

    /**
     * Removes a raw contact from the system address book (used when the user moves a contact into the
     * app address book). Must be called off the main thread.
     */
    @WorkerThread
    fun deleteContact(context: Context, rawContactId: Long): Boolean {
        return try {
            val deleted = context.contentResolver.delete(
                ContactsContract.RawContacts.CONTENT_URI,
                "${ContactsContract.RawContacts._ID} = ?",
                arrayOf(rawContactId.toString())
            )
            if (deleted > 0) {
                Log.i("$TAG Native contact [rawContactId=$rawContactId] removed from the system address book")
                true
            } else {
                Log.e("$TAG Native contact [rawContactId=$rawContactId] wasn't removed (no rows deleted)")
                false
            }
        } catch (t: Throwable) {
            Log.e("$TAG Failed to remove the native contact [rawContactId=$rawContactId]: $t")
            false
        }
    }

    /** First raw contact of an Android contact, preferring accounts the user can write into. */
    @WorkerThread
    private fun rawContactIdForContactId(context: Context, contactId: String): Long? {
        val fallback = arrayListOf<Long>()
        context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(
                ContactsContract.RawContacts._ID,
                ContactsContract.RawContacts.ACCOUNT_TYPE
            ),
            "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
            arrayOf(contactId),
            null
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(ContactsContract.RawContacts._ID)
            val typeColumn = cursor.getColumnIndexOrThrow(ContactsContract.RawContacts.ACCOUNT_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val type = cursor.getString(typeColumn)
                if (type != null && contactCapableAccountTypes.contains(type)) return id
                fallback.add(id)
            }
        }
        return fallback.firstOrNull()
    }

    /** Raw contact id of the first `Data` row matching [selection]. */
    @WorkerThread
    private fun queryRawContactId(context: Context, selection: String, args: Array<String>): Long? {
        return runCatching {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.RAW_CONTACT_ID),
                selection,
                args,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        }.getOrNull()
    }
}
