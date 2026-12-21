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
package org.linphone.ui.main.contacts.viewmodel

import androidx.annotation.AnyThread
import androidx.annotation.UiThread
import androidx.annotation.WorkerThread
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.contacts.ContactLoader.Companion.LINPHONE_ADDRESS_BOOK_FRIEND_LIST
import org.linphone.contacts.NativeContactsSaver
import org.linphone.core.Address
import org.linphone.core.Core
import org.linphone.core.Factory
import org.linphone.core.Friend
import org.linphone.core.FriendList
import org.linphone.core.FriendList.Status
import org.linphone.core.FriendPhoneNumber
import org.linphone.core.SubscribePolicy
import org.linphone.core.tools.Log
import org.linphone.ui.GenericViewModel
import org.linphone.ui.main.contacts.model.NewOrEditNumberOrAddressModel
import org.linphone.utils.Event
import org.linphone.utils.FileUtils
import org.linphone.utils.VCardUtils
import androidx.core.net.toUri
import org.linphone.utils.LinphoneUtils

class ContactNewOrEditViewModel
    @UiThread
    constructor() : GenericViewModel() {
    companion object {
        private const val TAG = "[Contact New/Edit View Model]"

        const val TEMP_PICTURE_NAME = "new_contact_temp_picture.jpg"
    }

    /** Where the contact is stored once the user saves. */
    enum class StorageTarget { LOCAL, NATIVE }

    /**
     * What the fragment still has to do after the core-level part of a save: where the contact lives
     * and whether the local friend must be dropped because the contact moved into the system book.
     */
    data class SavePlan(
        val target: StorageTarget,
        val localFriendRefKey: String,
        /** Delete the local friend after a successful write into the system address book. */
        val removeLocalFriend: Boolean
    )

    private lateinit var friend: Friend

    val id = MutableLiveData<String>()

    val isEdit = MutableLiveData<Boolean>()

    val picturePath = MutableLiveData<String>()

    val firstName = MutableLiveData<String>()

    val lastName = MutableLiveData<String>()

    val sipAddresses = ArrayList<NewOrEditNumberOrAddressModel>()

    val hideSipAddresses = MutableLiveData<Boolean>()

    val phoneNumbers = ArrayList<NewOrEditNumberOrAddressModel>()

    val company = MutableLiveData<String>()

    val jobTitle = MutableLiveData<String>()

    /** Explicit opt-in: also save this new contact into the device/Google address book. */
    val saveToNativeAddressBook = MutableLiveData<Boolean>().apply { value = false }

    /** Short description of the chosen native account ("Google", "Phone only", ...). */
    val nativeAccountSummary = MutableLiveData<String>()

    /** True while the contact being edited is stored in the system address book. */
    val storedInSystemBook = MutableLiveData<Boolean>()

    val saveChangesEvent: MutableLiveData<Event<SavePlan>> by lazy {
        MutableLiveData()
    }

    /** Emitted with the new ref key after the contact has been copied into the app address book. */
    val localCopyCreatedEvent: MutableLiveData<Event<String>> by lazy {
        MutableLiveData()
    }

    val friendFoundEvent = MutableLiveData<Event<Boolean>>()

    val addNewNumberOrAddressFieldEvent = MutableLiveData<Event<NewOrEditNumberOrAddressModel>>()

    val removeNewNumberOrAddressFieldEvent = MutableLiveData<Event<NewOrEditNumberOrAddressModel>>()

    private val sipAddressesBeforeEdit = arrayListOf<String>()

    private val phoneNumbersBeforeEdit = arrayListOf<String>()

    private val sipAddressesLinkedToPresence = arrayListOf<String>()

    private var nativeTargetAccount: android.accounts.Account? = null
    private var nativeTargetSelected = false

    /** Raw contact id in the system address book, resolved when a native contact is loaded. */
    private var systemRawContactId: Long? = null

    /** True when the contact that is currently being edited came from the system address book. */
    private var loadedFromSystemBook = false

    /** Friend object of the system copy while a contact is being moved into the app address book. */
    private var systemBookFriendCopy: Friend? = null

    init {
        hideSipAddresses.postValue(corePreferences.hideSipAddresses)
    }

    @UiThread
    fun findFriendByRefKey(refKey: String?) {
        reset()

        coreContext.postOnCoreThread { core ->
            friend = if (refKey.isNullOrEmpty()) {
                core.createFriend()
            } else {
                coreContext.contactsManager.findContactById(refKey) ?: core.createFriend()
            }
            val exists = !friend.refKey.isNullOrEmpty()
            isEdit.postValue(exists)

            if (exists) {
                Log.i("$TAG Found friend [${friend.name}] using ref key [$refKey]")
                firstName.postValue(friend.firstName.orEmpty())
                lastName.postValue(friend.lastName.orEmpty())

                id.postValue(friend.refKey ?: friend.vcard?.uid)

                val photo = friend.photo.orEmpty()
                if (photo.isNotEmpty()) {
                    picturePath.postValue(photo)
                }

                for (address in friend.addresses) {
                    val sipAddress = address.asStringUriOnly()
                    // Prevents showing presence address as editable when in fact it's not
                    if (!LinphoneUtils.isSipAddressLinkedToPhoneNumberByPresence(friend, sipAddress)) {
                        addSipAddress(sipAddress)
                        sipAddressesBeforeEdit.add(sipAddress)
                    } else {
                        sipAddressesLinkedToPresence.add(sipAddress)
                    }
                }

                for (number in friend.phoneNumbersWithLabel) {
                    phoneNumbersBeforeEdit.add(number.phoneNumber)
                    addPhoneNumber(number.phoneNumber, number.label)
                }

                company.postValue(friend.organization)
                jobTitle.postValue(friend.jobTitle)

                val nativeUri = friend.nativeUri
                // Read the friend data while we are still on the Core thread, the resolver query below
                // runs on IO and must not touch Core objects.
                val sipList = friend.addresses.map { it.asStringUriOnly() }
                val phoneList = friend.phoneNumbersWithLabel.map { it.phoneNumber }
                if (!nativeUri.isNullOrEmpty()) {
                    Log.i("$TAG Contact [${friend.name}] lives in the system address book")
                    loadedFromSystemBook = true
                    storedInSystemBook.postValue(true)
                    saveToNativeAddressBook.postValue(true)
                    viewModelScope.launch {
                        resolveSystemBookStorage(refKey, sipList, phoneList)
                    }
                } else {
                    loadedFromSystemBook = false
                    storedInSystemBook.postValue(false)
                }
            } else if (refKey.orEmpty().isNotEmpty()) {
                Log.e("$TAG No friend found using ref key [$refKey]")
            }

            addSipAddress()
            addPhoneNumber()

            friendFoundEvent.postValue(Event(exists))
        }
    }

    /**
     * Fills the new-contact form from a vCard file (a contact card received in a chat).
     * The vCard is parsed by the Core and the contact itself is created by the regular save flow,
     * so the user still reviews the fields and chooses where the contact is stored.
     */
    @UiThread
    fun prefillFromVCard(filePath: String) {
        reset()

        viewModelScope.launch {
            val content = withContext(Dispatchers.IO) {
                try {
                    File(filePath).readText()
                } catch (e: Exception) {
                    Log.e("$TAG Failed to read vCard file [$filePath]: $e")
                    null
                }
            }
            if (content.isNullOrEmpty()) {
                Log.e("$TAG No content in vCard file [$filePath], can't pre-fill the contact editor")
                showRedToast(R.string.file_viewer_vcard_parse_error_toast, R.drawable.warning_circle)
                friendFoundEvent.postValue(Event(false))
                return@launch
            }

            coreContext.postOnCoreThread { core ->
                if (!core.vcardSupported()) {
                    Log.e("$TAG vCard support isn't built in the SDK, can't pre-fill the contact editor")
                    prefillFromVCardFailed()
                    return@postOnCoreThread
                }

                val vcard = core.createVcardFromText(content)
                if (vcard == null) {
                    Log.e("$TAG Failed to parse vCard file [$filePath], can't pre-fill the contact editor")
                    prefillFromVCardFailed()
                    return@postOnCoreThread
                }

                val formattedName = vcard.fullName.orEmpty()
                val familyName = vcard.familyName.orEmpty()
                val givenName = vcard.givenName.orEmpty()
                // Some vCards only carry the formatted name (FN): keep it usable in the form
                val firstNameValue = if (givenName.isEmpty() && familyName.isEmpty()) {
                    formattedName
                } else {
                    givenName
                }
                Log.i("$TAG Pre-filling the new contact form with the vCard of [$formattedName]")

                firstName.postValue(firstNameValue)
                lastName.postValue(familyName)
                company.postValue(vcard.organization.orEmpty())
                jobTitle.postValue(vcard.jobTitle.orEmpty())

                for (address in vcard.sipAddresses) {
                    val sipAddress = runCatching { address.asStringUriOnly() }.getOrNull()
                    if (!sipAddress.isNullOrEmpty()) {
                        addSipAddress(sipAddress)
                    }
                }
                for (number in vcard.phoneNumbersWithLabel) {
                    if (number.phoneNumber.isNotEmpty()) {
                        addPhoneNumber(number.phoneNumber, number.label)
                    }
                }

                addSipAddress()
                addPhoneNumber()

                importVCardPicture(vcard.photo, firstNameValue, familyName, formattedName)

                friendFoundEvent.postValue(Event(false))
            }
        }
    }

    /** Copies the picture of a vCard into the app pictures directory so the contact keeps it. */
    @WorkerThread
    private fun importVCardPicture(
        photo: String?,
        firstNameValue: String,
        familyNameValue: String,
        formattedName: String
    ) {
        viewModelScope.launch {
            val photoPath = withContext(Dispatchers.IO) { VCardUtils.resolvePhotoPath(photo) }
            if (photoPath.isNullOrEmpty()) {
                Log.i("$TAG No usable picture in the vCard, the contact will have no avatar")
                return@launch
            }

            val extension = FileUtils.getExtensionFromFileName(photoPath)
            val baseName = "${firstNameValue}_$familyNameValue".trim('_')
            val flattenedName = (if (baseName.isEmpty()) formattedName else baseName)
                .replace(" ", "_")
                .replace(":", "")
            val dest = FileUtils.getFileStoragePath(
                "$flattenedName.$extension",
                isImage = true,
                overrideExisting = true
            )

            if (FileUtils.copyFile(FileUtils.getProperFilePath(photoPath).toUri(), dest)) {
                Log.i("$TAG vCard picture [$photoPath] copied to [${dest.absolutePath}]")
                picturePath.postValue(FileUtils.getProperFilePath(dest.absolutePath))
            } else {
                Log.e("$TAG Failed to copy vCard picture [$photoPath] to [${dest.absolutePath}]")
            }
        }
    }

    @WorkerThread
    private fun prefillFromVCardFailed() {
        showRedToast(R.string.file_viewer_vcard_parse_error_toast, R.drawable.warning_circle)
        coreContext.postOnMainThread {
            friendFoundEvent.value = Event(false)
        }
    }

    @AnyThread
    fun getPictureFileName(): String {
        val name = id.value ?: "${firstName.value.orEmpty().trim()}_${lastName.value.orEmpty().trim()}"
        val flattenedName = name.replace(" ", "_").replace(":", "")
        return "$flattenedName.jpg"
    }

    @UiThread
    fun saveChanges() {
        val fn = firstName.value.orEmpty().trim()
        val ln = lastName.value.orEmpty().trim()
        val organization = company.value.orEmpty().trim()
        if (fn.isEmpty() && ln.isEmpty() && organization.isEmpty()) {
            Log.e("$TAG At least a mandatory field wasn't filled, aborting save")
            showRedToast(R.string.contact_editor_mandatory_field_not_filled_toast, R.drawable.warning_circle)
            return
        }

        coreContext.postOnCoreThread { core ->
            val isNewContact = isEdit.value != true

            if (saveToNativeAddressBook.value == true) {
                // The system address book is the single source: the local copy (if one is still
                // there) is removed by the UI after a successful write into the phone.
                val removeLocal = isEdit.value == true &&
                    ::friend.isInitialized &&
                    friend.nativeUri.isNullOrEmpty()
                Log.i("$TAG Saving contact into the system address book only (removeLocalFriend=$removeLocal)")
                saveChangesEvent.postValue(
                    Event(
                        SavePlan(
                            target = StorageTarget.NATIVE,
                            localFriendRefKey = "",
                            removeLocalFriend = removeLocal
                        )
                    )
                )
                return@postOnCoreThread
            }

            if (!::friend.isInitialized) {
                friend = core.createFriend()
            }
            val name = buildDisplayName(fn, ln, organization)

            if (isNewContact) {
                Log.i("$TAG Creating a new contact in the app address book")
                val (created, status) = createLocalFriend(core, name)
                coreContext.contactsManager.newContactAdded(created)
                coreContext.contactsManager.notifyContactsListChanged()
                saveChangesEvent.postValue(
                    Event(
                        SavePlan(
                            target = StorageTarget.LOCAL,
                            localFriendRefKey = if (status == Status.OK) created.refKey.orEmpty() else "",
                            removeLocalFriend = false
                        )
                    )
                )
                return@postOnCoreThread
            }

            friend.edit()
            applyFormValuesToFriend(friend, name)
            Log.i("$TAG Finished applying changes to existing friend")
            friend.done()

            coreContext.contactsManager.newContactAdded(friend)
            coreContext.contactsManager.notifyContactsListChanged()

            saveChangesEvent.postValue(
                Event(
                    SavePlan(
                        target = StorageTarget.LOCAL,
                        localFriendRefKey = friend.refKey.orEmpty(),
                        removeLocalFriend = false
                    )
                )
            )
        }
    }

    /** Raw contact id of the contact in the system address book, when known. */
    @UiThread
    fun systemBookRawContactId(): Long? = systemRawContactId

    /** Removes the local friend of a contact that has just been moved into the system address book. */
    @UiThread
    fun removeLocalFriendAfterMoveToSystem() {
        coreContext.postOnCoreThread {
            if (::friend.isInitialized && friend.nativeUri.isNullOrEmpty()) {
                Log.i("$TAG Contact [${friend.name}] moved into the system address book, removing the local copy")
                friend.remove()
                coreContext.contactsManager.notifyContactsListChanged()
            }
        }
    }

    /**
     * Removes the system book friend (the imported copy) of a contact moved into the app address book.
     * Safe to call several times: the reference is dropped after the first call.
     */
    @UiThread
    fun removeSystemBookFriendAfterMoveToLocal() {
        val systemCopy = systemBookFriendCopy
        systemBookFriendCopy = null
        if (systemCopy == null) {
            return
        }
        coreContext.postOnCoreThread {
            Log.i("$TAG Removing the system copy [${systemCopy.name}] of the contact moved into the app address book")
            systemCopy.remove()
            coreContext.contactsManager.notifyContactsListChanged()
        }
    }

    /**
     * Copies the current editor values into the app address book and continues the edit with that
     * local contact. Called after the user confirms moving a contact out of the system address book:
     * the contact has to exist in the app book *before* the system entry is deleted, otherwise
     * cancelling the edit would erase it from everywhere.
     */
    @UiThread
    fun createLocalCopyFromCurrentValues() {
        val fn = firstName.value.orEmpty().trim()
        val ln = lastName.value.orEmpty().trim()
        val organization = company.value.orEmpty().trim()
        if (fn.isEmpty() && ln.isEmpty() && organization.isEmpty()) {
            Log.e("$TAG No name to store the contact in the app address book, aborting the move")
            localCopyCreatedEvent.postValue(Event(""))
            return
        }
        val name = buildDisplayName(fn, ln, organization)

        coreContext.postOnCoreThread { core ->
            val (created, status) = createLocalFriend(core, name)
            if (status != Status.OK) {
                Log.e("$TAG Failed to store the contact in the app address book, keeping the system copy")
                localCopyCreatedEvent.postValue(Event(""))
                return@postOnCoreThread
            }

            Log.i("$TAG Contact [${created.name}] stored in the app address book with ref key [${created.refKey}]")
            systemBookFriendCopy = if (::friend.isInitialized) friend else null
            friend = created
            isEdit.postValue(true)
            id.postValue(created.refKey)
            loadedFromSystemBook = false
            systemRawContactId = null
            storedInSystemBook.postValue(false)
            coreContext.contactsManager.newContactAdded(created)
            coreContext.contactsManager.notifyContactsListChanged()
            // The imported copy is not needed anymore, the contact now lives in the app address book.
            removeSystemBookFriendAfterMoveToLocal()
            localCopyCreatedEvent.postValue(Event(created.refKey.orEmpty()))
        }
    }

    @AnyThread
    private fun buildDisplayName(
        firstName: String,
        lastName: String,
        organization: String
    ): String = if (firstName.isNotEmpty() && lastName.isNotEmpty()) {
        "$firstName $lastName"
    } else {
        firstName.ifEmpty {
            lastName.ifEmpty {
                organization.ifEmpty {
                    "<Unknown>"
                }
            }
        }
    }

    /** Creates a friend in the app address book from the current editor values. Core thread only. */
    @WorkerThread
    private fun createLocalFriend(core: Core, name: String): Pair<Friend, Status> {
        val created = core.createFriend()
        created.edit()
        applyFormValuesToFriend(created, name)
        created.vcard?.generateUniqueId()
        created.refKey = created.vcard?.uid
        Log.i("$TAG Newly created friend will have generated ref key [${created.refKey}]")
        created.isSubscribesEnabled = false
        // Disable peer to peer short term presence
        created.incSubscribePolicy = SubscribePolicy.SPDeny
        created.done()

        val fl = localFriendListToStoreNewContacts(core)
        val status = fl.addFriend(created)
        if (status == Status.OK) {
            Log.i("$TAG Contact successfully created in [${fl.displayName}], updating subscriptions")
            fl.updateSubscriptions()
            if (fl.type == FriendList.Type.CardDAV) {
                Log.i("$TAG Contact successfully created into CardDAV friend list, synchronizing it")
                fl.synchronizeFriendsFromServer()
            }
        } else {
            Log.e("$TAG Failed to add contact to friend list [${fl.displayName}]!")
        }
        return Pair(created, status)
    }

    @WorkerThread
    private fun localFriendListToStoreNewContacts(core: Core): FriendList {
        val friendListNameToStoreFriends = corePreferences.friendListInWhichStoreNewlyCreatedFriends
        Log.i(
            "$TAG Looking for friend list with name [$friendListNameToStoreFriends] to use to store newly created contact"
        )
        val friendList = core.getFriendListByName(friendListNameToStoreFriends)
            ?: core.getFriendListByName(LINPHONE_ADDRESS_BOOK_FRIEND_LIST)
        val fl = friendList ?: core.createFriendList()
        if (friendList == null) {
            Log.w(
                "$TAG Locally saved friend list [$friendListNameToStoreFriends] didn't exist yet, creating [$LINPHONE_ADDRESS_BOOK_FRIEND_LIST]"
            )
            fl.isDatabaseStorageEnabled = true // We do want to store friends created in app in DB
            fl.displayName = LINPHONE_ADDRESS_BOOK_FRIEND_LIST
            core.addFriendList(fl)
        }
        return fl
    }

    /** Applies the current editor values to [target]. Core thread only. */
    @WorkerThread
    private fun applyFormValuesToFriend(target: Friend, name: String) {
        target.name = name
        target.firstName = firstName.value.orEmpty().trim()
        target.lastName = lastName.value.orEmpty().trim()

        val picture = picturePath.value.orEmpty()
        if (picture.isNotEmpty()) {
            if (picture.contains(TEMP_PICTURE_NAME)) {
                val newFile = FileUtils.getFileStoragePath(
                    getPictureFileName(),
                    isImage = true,
                    overrideExisting = true
                )
                val oldFile = FileUtils.getProperFilePath(picture).toUri()
                viewModelScope.launch {
                    FileUtils.copyFile(oldFile, newFile)
                }
                val newPicture = FileUtils.getProperFilePath(newFile.absolutePath)
                Log.i("$TAG Temporary picture [$picture] copied to [$newPicture]")
                target.photo = newPicture
            } else {
                target.photo = FileUtils.getProperFilePath(picture)
            }
        } else {
            target.photo = null
        }

        target.organization = company.value.orEmpty().trim()
        target.jobTitle = jobTitle.value.orEmpty().trim()

        updateAddresses(target)
        updatePhoneNumbers(target)
    }

    @UiThread
    fun applyNativeAccountChoice(account: android.accounts.Account?, summary: String) {
        nativeTargetAccount = account
        nativeTargetSelected = true
        nativeAccountSummary.value = summary
    }

    @UiThread
    fun clearNativeAccountChoice() {
        nativeTargetAccount = null
        nativeTargetSelected = false
        // Empty rather than null: the summary LiveData is a non-null String, as the other fields
        nativeAccountSummary.value = ""
    }

    @UiThread
    fun isNativeTargetSelected(): Boolean = nativeTargetSelected

    @UiThread
    fun nativeTargetAccountForSave(): android.accounts.Account? = nativeTargetAccount

    /** Builds the payload for the native address book; null when the option is off/no target. */
    @UiThread
    fun buildNativeContactToSave(): NativeContactsSaver.ContactToSave? {
        if (saveToNativeAddressBook.value != true || !nativeTargetSelected) return null
        val fName = firstName.value.orEmpty().trim()
        val lName = lastName.value.orEmpty().trim()
        val org = company.value.orEmpty().trim()
        val job = jobTitle.value.orEmpty().trim()
        val display = when {
            fName.isNotEmpty() && lName.isNotEmpty() -> "$fName $lName"
            fName.isNotEmpty() -> fName
            lName.isNotEmpty() -> lName
            org.isNotEmpty() -> org
            else -> ""
        }
        val phones = phoneNumbers.mapNotNull { model ->
            val number = model.value.value.orEmpty().trim()
            if (number.isEmpty()) null else number to NativeContactsSaver.phoneTypeForLabel(model.label)
        }
        val sip = sipAddresses.mapNotNull { model ->
            val address = model.value.value.orEmpty().trim()
            if (address.isEmpty()) null else address
        }
        val payload = NativeContactsSaver.ContactToSave(
            displayName = display,
            firstName = fName,
            lastName = lName,
            organization = org,
            jobTitle = job,
            phoneNumbers = phones,
            sipAddresses = sip
        )
        return if (payload.isEmpty()) null else payload
    }

    @WorkerThread
    fun addSipAddress(address: String = "", requestFieldToBeAddedInUi: Boolean = false) {
        val newModel = NewOrEditNumberOrAddressModel(address, true, "", {
            if (address.isEmpty()) {
                coreContext.postOnCoreThread {
                    addSipAddress(requestFieldToBeAddedInUi = true)
                }
            }
        }, { model ->
            coreContext.postOnCoreThread {
                removeModel(model)
            }
        })
        sipAddresses.add(newModel)

        if (requestFieldToBeAddedInUi) {
            addNewNumberOrAddressFieldEvent.postValue(Event(newModel))
        }
    }

    @WorkerThread
    private fun addPhoneNumber(
        number: String = "",
        label: String? = "",
        requestFieldToBeAddedInUi: Boolean = false
    ) {
        val newModel = NewOrEditNumberOrAddressModel(number, false, label, {
            if (number.isEmpty()) {
                coreContext.postOnCoreThread {
                    addPhoneNumber(requestFieldToBeAddedInUi = true)
                }
            }
        }, { model ->
            coreContext.postOnCoreThread {
                removeModel(model)
            }
        })
        phoneNumbers.add(newModel)

        if (requestFieldToBeAddedInUi) {
            addNewNumberOrAddressFieldEvent.postValue(Event(newModel))
        }
    }

    @WorkerThread
    private fun removeModel(model: NewOrEditNumberOrAddressModel) {
        if (model.isSip) {
            sipAddresses.remove(model)
        } else {
            phoneNumbers.remove(model)
        }
        removeNewNumberOrAddressFieldEvent.postValue(Event(model))
    }

    @UiThread
    private fun reset() {
        isEdit.value = false
        picturePath.value = ""
        firstName.value = ""
        lastName.value = ""
        sipAddresses.clear()
        phoneNumbers.clear()
        company.value = ""
        jobTitle.value = ""
        sipAddressesBeforeEdit.clear()
        phoneNumbersBeforeEdit.clear()
        sipAddressesLinkedToPresence.clear()
        saveToNativeAddressBook.value = false
        storedInSystemBook.value = false
        nativeAccountSummary.value = ""
        loadedFromSystemBook = false
        systemRawContactId = null
        systemBookFriendCopy = null
    }

    /**
     * Resolves where the contact being edited is actually stored: the raw contact id in the system
     * address book (needed to update it instead of inserting a copy) and the account it belongs to.
     */
    @UiThread
    private suspend fun resolveSystemBookStorage(
        contactId: String?,
        sipAddresses: List<String>,
        phoneNumbers: List<String>
    ) {
        val context = coreContext.context
        val resolved = withContext(Dispatchers.IO) {
            val rawContactId = NativeContactsSaver.findRawContactId(
                context,
                contactId,
                sipAddresses,
                phoneNumbers
            )
            val account = rawContactId?.let { NativeContactsSaver.accountForRawContact(context, it) }
            Pair(rawContactId, account)
        }
        systemRawContactId = resolved.first
        nativeTargetAccount = resolved.second
        nativeTargetSelected = true
        val label = resolved.second?.let { NativeContactsSaver.accountLabel(it) }
            ?: context.getString(R.string.contact_native_account_phone_only)
        nativeAccountSummary.value = context.getString(R.string.contact_native_account_summary, label)
        Log.i(
            "$TAG Contact is stored in the system address book [rawContactId=$systemRawContactId] " +
                "with account [${resolved.second?.type ?: "phone only"}]"
        )
    }

    /** True while the edited contact is stored in the system address book (system book must be updated). */
    @UiThread
    fun isStoredInSystemBook(): Boolean = loadedFromSystemBook

    @UiThread
    fun isPendingChanges(): Boolean {
        if (isEdit.value == true) {
            Log.i("$TAG Contact is being edited, checking if at least one field has changed")
            if (firstName.value.orEmpty() != friend.firstName.orEmpty()) return true
            if (lastName.value.orEmpty() != friend.lastName.orEmpty()) return true
            if (picturePath.value.orEmpty() != friend.photo.orEmpty()) return true
            if (company.value.orEmpty() != friend.organization.orEmpty()) return true
            if (jobTitle.value.orEmpty() != friend.jobTitle.orEmpty()) return true

            for (sipAddress in sipAddressesBeforeEdit) {
                if (sipAddressesLinkedToPresence.contains(sipAddress)) continue

                val found = sipAddresses.find {
                    it.isSip && it.value.value.orEmpty() == sipAddress
                }
                if (found == null) return true
            }
            for (address in sipAddresses) {
                val sipAddress = address.value.value.orEmpty()
                if (sipAddress.isEmpty()) continue

                val found = sipAddressesBeforeEdit.find {
                    it == sipAddress
                }
                if (found == null) return true
            }
            for (number in phoneNumbersBeforeEdit) {
                val found = phoneNumbers.find {
                    !it.isSip && it.value.value.orEmpty() == number
                }
                if (found == null) return true
            }
            for (number in phoneNumbers) {
                if (number.value.value.orEmpty().isEmpty()) continue

                val found = phoneNumbersBeforeEdit.find {
                    it == number.value.value.orEmpty()
                }
                if (found == null) return true
            }

            return false
        }

        Log.i("$TAG Checking if at least a field of the new contact form has been filled")
        return !picturePath.value.isNullOrEmpty() ||
            !firstName.value.isNullOrEmpty() ||
            !lastName.value.isNullOrEmpty() ||
            !sipAddresses.firstOrNull()?.value?.value.isNullOrEmpty() ||
            !phoneNumbers.firstOrNull()?.value?.value.isNullOrEmpty() ||
            !company.value.isNullOrEmpty() ||
            !jobTitle.value.isNullOrEmpty()
    }

    @WorkerThread
    private fun updateAddresses(friend: Friend) {
        val core = coreContext.core

        val toKeep = arrayListOf<Address>()
        for (address in sipAddresses) {
            val data = address.value.value.orEmpty().trim()
            if (data.isNotEmpty()) {
                val parsedAddress = core.interpretUrl(data, false)
                if (parsedAddress != null) {
                    toKeep.add(parsedAddress)
                }
            }
        }
        val toRemove = arrayListOf<Address>()
        val toAdd = arrayListOf<Address>()

        for (newAddress in toKeep) {
            var found = false
            for (oldAddress in friend.addresses) {
                if (oldAddress.weakEqual(newAddress)) {
                    found = true
                    break
                }
            }
            if (!found) {
                Log.i(
                    "$TAG Address [${newAddress.asStringUriOnly()}] doesn't exist yet in friend, adding it"
                )
                toAdd.add(newAddress)
            }
        }
        for (oldAddress in friend.addresses) {
            var found = false
            for (newAddress in toKeep) {
                if (oldAddress.weakEqual(newAddress)) {
                    found = true
                    break
                }
            }
            if (!found) {
                Log.i(
                    "$TAG Address [${oldAddress.asStringUriOnly()}] no longer exists, removing it"
                )
                toRemove.add(oldAddress)
            }
        }
        for (address in toRemove) {
            friend.removeAddress(address)
        }
        for (address in toAdd) {
            friend.addAddress(address)
        }
    }

    @WorkerThread
    private fun updatePhoneNumbers(friend: Friend) {
        val toKeep = arrayListOf<FriendPhoneNumber>()
        for (number in phoneNumbers) {
            val data = number.value.value.orEmpty().trim()
            val label = number.label.orEmpty()
            if (data.isNotEmpty()) {
                val phoneNumber = Factory.instance().createFriendPhoneNumber(data, label)
                toKeep.add(phoneNumber)
            }
        }
        val toRemove = arrayListOf<FriendPhoneNumber>()
        val toAdd = arrayListOf<FriendPhoneNumber>()

        for (newNumber in toKeep) {
            var found = false
            for (oldNumber in friend.phoneNumbersWithLabel) {
                if (oldNumber.phoneNumber == newNumber.phoneNumber) {
                    found = true
                    break
                }
            }
            if (!found) {
                Log.i(
                    "$TAG Phone number [${newNumber.phoneNumber}] doesn't exist yet in friend, adding it"
                )
                toAdd.add(newNumber)
            }
        }
        for (oldNumber in friend.phoneNumbersWithLabel) {
            var found = false
            for (newNumber in toKeep) {
                if (oldNumber.phoneNumber == newNumber.phoneNumber && (newNumber.label.isNullOrEmpty() || newNumber.label == oldNumber.label)) {
                    found = true
                    break
                }
            }
            if (!found) {
                Log.i(
                    "$TAG Phone number [${oldNumber.phoneNumber}](${oldNumber.label}) no longer exists, removing it"
                )
                toRemove.add(oldNumber)
            }
        }
        for (address in toRemove) {
            friend.removePhoneNumberWithLabel(address)
        }
        for (address in toAdd) {
            friend.addPhoneNumberWithLabel(address)
        }
    }
}
