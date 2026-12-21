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
package org.linphone.ui.main.contacts.fragment

import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.UiThread
import androidx.databinding.DataBindingUtil
import androidx.databinding.ViewDataBinding
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.navigation.navGraphViewModels
import kotlinx.coroutines.launch
import org.linphone.BR
import org.linphone.R
import org.linphone.core.tools.Log
import org.linphone.databinding.ContactNewOrEditFragmentBinding
import org.linphone.ui.GenericActivity
import org.linphone.ui.main.MainActivity
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.ui.main.contacts.model.NewOrEditNumberOrAddressModel
import org.linphone.ui.main.contacts.viewmodel.ContactNewOrEditViewModel
import org.linphone.ui.main.contacts.viewmodel.ContactNewOrEditViewModel.SavePlan
import org.linphone.ui.main.contacts.viewmodel.ContactNewOrEditViewModel.StorageTarget
import org.linphone.ui.main.fragment.SlidingPaneChildFragment
import org.linphone.utils.ConfirmationDialogModel
import org.linphone.utils.DialogUtils
import org.linphone.utils.FileUtils
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.linphone.contacts.NativeContactsSaver

@UiThread
class EditContactFragment : SlidingPaneChildFragment() {
    companion object {
        private const val TAG = "[Edit Contact Fragment]"
    }

    private lateinit var binding: ContactNewOrEditFragmentBinding

    private val viewModel: ContactNewOrEditViewModel by navGraphViewModels(
        R.id.contact_nav_graph
    )

    private val args: EditContactFragmentArgs by navArgs()

    /** Prevents the switch listener from reacting to a programmatic state update. */
    private var switchUpdateInProgress = false

    /** Save requested by the view model that still owes a write into the system address book. */
    private var pendingPlan: SavePlan? = null

    /** Raw contact id captured before the contact is copied into the app address book. */
    private var pendingSystemCopyRawContactId: Long? = null

    private var pendingNativeAccountPicker = false
    private var nativeAccountDialogChosen = false

    private val contactsPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val plan = pendingPlan
        if (plan != null) {
            pendingPlan = null
            if (hasWriteContactsPermission()) {
                performNativeSave(plan)
            } else {
                (requireActivity() as GenericActivity).showRedToast(
                    getString(R.string.contact_native_permission_denied_toast),
                    R.drawable.warning_circle
                )
            }
            return@registerForActivityResult
        }
        if (pendingNativeAccountPicker) {
            pendingNativeAccountPicker = false
            if (hasWriteContactsPermission() && hasGetAccountsPermission()) {
                showNativeAccountPicker()
            } else {
                viewModel.clearNativeAccountChoice()
                switchUpdateInProgress = true
                binding.nativeSaveSwitch?.isChecked = false
                switchUpdateInProgress = false
                (requireActivity() as GenericActivity).showRedToast(
                    getString(R.string.contact_native_accounts_unavailable_toast),
                    R.drawable.warning_circle
                )
            }
        }
    }

    private val backPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            showAbortConfirmationDialogIfPendingChanges()
        }
    }

    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            Log.i("$TAG Picture picked [$uri]")
            val localFileName = FileUtils.getFileStoragePath(
                viewModel.getPictureFileName(),
                isImage = true,
                overrideExisting = true
            )
            lifecycleScope.launch {
                if (FileUtils.copyFile(uri, localFileName)) {
                    val newPath = FileUtils.getProperFilePath(
                        localFileName.absolutePath
                    )
                    Log.i("$TAG Copied file [$uri] to [$newPath]")
                    viewModel.picturePath.value = newPath
                } else {
                    Log.e(
                        "$TAG Failed to copy file from [$uri] to [${localFileName.absolutePath}]"
                    )
                }
            }
        } else {
            Log.w("$TAG No picture picked")
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = ContactNewOrEditFragmentBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        postponeEnterTransition()
        super.onViewCreated(view, savedInstanceState)

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            backPressedCallback
        )

        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = viewModel
        observeToastEvents(viewModel)

        // The edit screen always offers the storage choice: the app address book or the system one.
        binding.nativeSaveContent?.visibility = View.VISIBLE
        binding.nativeSaveTitle?.setText(R.string.contact_native_save_title_edit)

        viewModel.storedInSystemBook.observe(viewLifecycleOwner) { inSystemBook ->
            binding.nativeSaveSubtitle?.setText(
                if (inSystemBook == true) {
                    R.string.contact_native_save_subtitle_edit_system
                } else {
                    R.string.contact_native_save_subtitle_edit_local
                }
            )
        }

        viewModel.localCopyCreatedEvent.observe(viewLifecycleOwner) {
            it.consume { refKey ->
                if (refKey.isEmpty()) {
                    // The local copy could not be created: keep the system entry and the switch on.
                    Log.e("$TAG The contact wasn't copied into the app address book, keeping the system one")
                    pendingSystemCopyRawContactId = null
                    (requireActivity() as GenericActivity).showRedToast(
                        getString(R.string.contact_native_move_copy_failed_toast),
                        R.drawable.warning_circle
                    )
                    switchUpdateInProgress = true
                    binding.nativeSaveSwitch?.isChecked = true
                    switchUpdateInProgress = false
                } else {
                    removeSystemCopyAfterLocalCopyCreation()
                }
            }
        }

        viewModel.saveToNativeAddressBook.observe(viewLifecycleOwner) { enabled ->
            switchUpdateInProgress = true
            binding.nativeSaveSwitch?.isChecked = enabled == true
            switchUpdateInProgress = false
        }

        binding.nativeSaveSwitch?.setOnCheckedChangeListener { _, checked ->
            if (switchUpdateInProgress) return@setOnCheckedChangeListener
            if (checked) {
                viewModel.saveToNativeAddressBook.value = true
                if (!viewModel.isNativeTargetSelected()) {
                    requestNativeAccountPicker()
                }
            } else if (viewModel.isStoredInSystemBook()) {
                // Moving a contact out of the system address book: ask for confirmation, the system
                // copy is removed once the user saves.
                askConfirmationToMoveIntoAppAddressBook()
            } else {
                viewModel.saveToNativeAddressBook.value = false
                viewModel.clearNativeAccountChoice()
            }
        }

        val refKey = args.contactRefKey
        Log.i("$TAG Looking up for contact with ref key [$refKey]")
        viewModel.findFriendByRefKey(refKey)

        binding.setBackClickListener {
            showAbortConfirmationDialogIfPendingChanges()
        }

        binding.setPickImageClickListener {
            pickImage()
        }

        binding.setDeleteImageClickListener {
            viewModel.picturePath.value = ""
        }

        viewModel.saveChangesEvent.observe(viewLifecycleOwner) {
            it.consume { plan ->
                handleSavePlan(plan)
            }
        }

        viewModel.friendFoundEvent.observe(viewLifecycleOwner) {
            it.consume { found ->
                if (found) {
                    binding.sipAddresses.removeAllViews()
                    for (items in viewModel.sipAddresses) {
                        addCell(items)
                    }
                    binding.phoneNumbers.removeAllViews()
                    for (items in viewModel.phoneNumbers) {
                        addCell(items)
                    }
                    startPostponedEnterTransition()
                }
            }
        }

        viewModel.addNewNumberOrAddressFieldEvent.observe(viewLifecycleOwner) {
            it.consume { model ->
                addCell(model)
            }
        }

        viewModel.removeNewNumberOrAddressFieldEvent.observe(viewLifecycleOwner) {
            it.consume { model ->
                removeCell(model)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        backPressedCallback.isEnabled = true
    }

    private fun addCell(model: NewOrEditNumberOrAddressModel) {
        val inflater = requireContext().getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater
        val parent = if (model.isSip) binding.sipAddresses else binding.phoneNumbers

        val cellBinding = DataBindingUtil.inflate<ViewDataBinding>(
            inflater,
            R.layout.contact_new_or_edit_cell,
            parent,
            false
        )
        cellBinding.setVariable(BR.model, model)
        cellBinding.lifecycleOwner = (requireActivity() as MainActivity)

        parent.addView(cellBinding.root)
    }

    private fun removeCell(model: NewOrEditNumberOrAddressModel) {
        val parent = if (model.isSip) binding.sipAddresses else binding.phoneNumbers
        parent.removeAllViews()
        val source = if (model.isSip) viewModel.sipAddresses else viewModel.phoneNumbers
        for (items in source) {
            addCell(items)
        }
    }

    private fun pickImage() {
        try {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (anfe: ActivityNotFoundException) {
            Log.e("$TAG Failed to start media picker: $anfe")
        }
    }

    private fun showAbortConfirmationDialogIfPendingChanges() {
        if (!viewModel.isPendingChanges()) {
            Log.i("$TAG No changes detected, do not show confirmation dialog")
            backPressedCallback.isEnabled = false
            findNavController().popBackStack()
            return
        }

        val model = ConfirmationDialogModel()
        val dialog = DialogUtils.getCancelContactChangesConfirmationDialog(
            requireActivity(),
            model
        )

        model.dismissEvent.observe(viewLifecycleOwner) {
            it.consume {
                dialog.dismiss()
            }
        }

        model.confirmEvent.observe(viewLifecycleOwner) {
            it.consume {
                backPressedCallback.isEnabled = false
                findNavController().popBackStack()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    /** Routes a save request to the system address book, or finishes in-app when no native write is owed. */
    private fun handleSavePlan(plan: SavePlan) {
        when {
            plan.target == StorageTarget.NATIVE -> {
                Log.i("$TAG Save goes into the system address book")
                pendingPlan = plan
                if (hasWriteContactsPermission()) {
                    performNativeSave(plan)
                } else {
                    contactsPermissionsLauncher.launch(arrayOf(Manifest.permission.WRITE_CONTACTS))
                }
            }
            plan.localFriendRefKey.isEmpty() -> {
                (requireActivity() as GenericActivity).showRedToast(
                    getString(R.string.contact_editor_error_saving_changes_toast),
                    R.drawable.warning_circle
                )
            }
            else -> {
                Log.i("$TAG Changes were applied, going back to details page")
                finishWithSavedToast()
            }
        }
    }

    /** Updates the existing system contact (or inserts a new one when nothing matches). */
    private fun performNativeSave(plan: SavePlan) {
        val context = requireContext()
        val data = viewModel.buildNativeContactToSave()
        if (data == null) {
            Log.e("$TAG Nothing to write into the system address book, aborting the save")
            (requireActivity() as GenericActivity).showRedToast(
                getString(R.string.contact_editor_error_saving_changes_toast),
                R.drawable.warning_circle
            )
            return
        }
        val account = viewModel.nativeTargetAccountForSave()
        val contactId = if (viewModel.isStoredInSystemBook()) args.contactRefKey else null
        val knownRawContactId = viewModel.systemBookRawContactId()

        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                val rawContactId = knownRawContactId
                    ?: NativeContactsSaver.findRawContactId(
                        context,
                        contactId,
                        data.sipAddresses,
                        data.phoneNumbers.map { it.first }
                    )
                if (rawContactId != null) {
                    Log.i("$TAG Updating the existing system contact [rawContactId=$rawContactId]")
                    NativeContactsSaver.updateContact(context, rawContactId, data)
                } else {
                    Log.i("$TAG No matching system contact, inserting a new one")
                    NativeContactsSaver.insertContact(context, account, data)
                }
            }

            if (!saved) {
                (requireActivity() as GenericActivity).showRedToast(
                    getString(R.string.contact_native_failed_toast),
                    R.drawable.warning_circle
                )
                return@launch
            }

            if (plan.removeLocalFriend) {
                viewModel.removeLocalFriendAfterMoveToSystem()
                (requireActivity() as GenericActivity).showGreenToast(
                    getString(R.string.contact_native_move_to_system_toast),
                    R.drawable.info
                )
            } else {
                (requireActivity() as GenericActivity).showGreenToast(
                    getString(R.string.contact_editor_saved_changes_toast),
                    R.drawable.info
                )
            }

            reloadNativeContacts()
            backPressedCallback.isEnabled = false
            findNavController().popBackStack()
        }
    }

    private fun finishWithSavedToast() {
        (requireActivity() as GenericActivity).showGreenToast(
            getString(R.string.contact_editor_saved_changes_toast),
            R.drawable.info
        )
        backPressedCallback.isEnabled = false
        findNavController().popBackStack()
    }

    /** Re-imports the system address book so the list matches it without restarting the app. */
    private fun reloadNativeContacts() {
        try {
            coreContext.contactsManager.loadContacts(requireActivity() as MainActivity)
        } catch (e: Exception) {
            Log.e("$TAG Failed to reload the system address book: $e")
        }
    }

    private fun hasWriteContactsPermission(): Boolean = ContextCompat.checkSelfPermission(
        requireContext(),
        Manifest.permission.WRITE_CONTACTS
    ) == PackageManager.PERMISSION_GRANTED

    private fun hasGetAccountsPermission(): Boolean = ContextCompat.checkSelfPermission(
        requireContext(),
        Manifest.permission.GET_ACCOUNTS
    ) == PackageManager.PERMISSION_GRANTED

    /** Ensures WRITE_CONTACTS + GET_ACCOUNTS, then opens the native-account picker. */
    private fun requestNativeAccountPicker() {
        if (hasWriteContactsPermission() && hasGetAccountsPermission()) {
            showNativeAccountPicker()
            return
        }
        pendingNativeAccountPicker = true
        val permissions = arrayListOf<String>()
        if (!hasWriteContactsPermission()) permissions.add(Manifest.permission.WRITE_CONTACTS)
        if (!hasGetAccountsPermission()) permissions.add(Manifest.permission.GET_ACCOUNTS)
        contactsPermissionsLauncher.launch(permissions.toTypedArray())
    }

    private fun showNativeAccountPicker() {
        val context = requireContext()
        nativeAccountDialogChosen = false
        val choices = NativeContactsSaver.queryAccountChoices(context)
        val items = arrayListOf<String>()
        items.add(getString(R.string.contact_native_account_phone_only))
        choices.forEach { items.add(it.displayName) }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.contact_native_account_pick_title)
            .setItems(items.toTypedArray()) { _, which ->
                nativeAccountDialogChosen = true
                val label = if (which == 0) {
                    getString(R.string.contact_native_account_phone_only)
                } else {
                    choices[which - 1].displayName
                }
                viewModel.applyNativeAccountChoice(
                    if (which == 0) null else choices[which - 1].account,
                    getString(R.string.contact_native_account_summary, label)
                )
            }
            .setOnDismissListener {
                if (!nativeAccountDialogChosen) {
                    viewModel.clearNativeAccountChoice()
                    switchUpdateInProgress = true
                    binding.nativeSaveSwitch?.isChecked = false
                    switchUpdateInProgress = false
                }
            }
            .show()
    }

    /** Confirms moving a contact out of the system address book into the app one. */
    private fun askConfirmationToMoveIntoAppAddressBook() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.contact_native_move_to_local_title)
            .setMessage(R.string.contact_native_move_to_local_message)
            .setPositiveButton(R.string.contact_native_move_to_local_confirm) { _, _ ->
                moveContactIntoAppAddressBook()
            }
            .setNegativeButton(R.string.contact_native_move_to_local_cancel) { _, _ ->
                Log.i("$TAG User cancelled moving the contact, keeping it in the system address book")
                switchUpdateInProgress = true
                binding.nativeSaveSwitch?.isChecked = true
                switchUpdateInProgress = false
            }
            .show()
    }

    /**
     * Moves the contact out of the system address book. The current editor values are stored in the
     * app address book *first*, so cancelling the edit can't lose the contact; only then the system
     * entry is removed. From there on it is an ordinary contact of the app address book.
     */
    private fun moveContactIntoAppAddressBook() {
        Log.i("$TAG User confirmed the move into the app address book, creating the local copy first")
        pendingSystemCopyRawContactId = viewModel.systemBookRawContactId()
        viewModel.saveToNativeAddressBook.value = false
        viewModel.clearNativeAccountChoice()
        viewModel.createLocalCopyFromCurrentValues()
    }

    private fun removeSystemCopyAfterLocalCopyCreation() {
        val rawContactId = pendingSystemCopyRawContactId
        pendingSystemCopyRawContactId = null
        if (rawContactId == null) {
            Log.e("$TAG Can't remove the system copy: its raw contact id is unknown")
            (requireActivity() as GenericActivity).showRedToast(
                getString(R.string.contact_native_move_failed_toast),
                R.drawable.warning_circle
            )
            return
        }
        lifecycleScope.launch {
            val removed = withContext(Dispatchers.IO) {
                NativeContactsSaver.deleteContact(requireContext(), rawContactId)
            }
            if (removed) {
                (requireActivity() as GenericActivity).showGreenToast(
                    getString(R.string.contact_native_move_to_local_toast),
                    R.drawable.info
                )
                reloadNativeContacts()
            } else {
                (requireActivity() as GenericActivity).showRedToast(
                    getString(R.string.contact_native_move_failed_toast),
                    R.drawable.warning_circle
                )
            }
        }
    }
}
