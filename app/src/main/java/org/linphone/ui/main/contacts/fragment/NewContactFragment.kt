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

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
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
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import kotlinx.coroutines.launch
import org.linphone.BR
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.R
import org.linphone.core.tools.Log
import org.linphone.databinding.ContactNewOrEditFragmentBinding
import org.linphone.ui.GenericActivity
import org.linphone.ui.main.MainActivity
import org.linphone.ui.main.contacts.model.NewOrEditNumberOrAddressModel
import org.linphone.ui.main.contacts.viewmodel.ContactNewOrEditViewModel
import org.linphone.ui.main.fragment.GenericMainFragment
import org.linphone.utils.ConfirmationDialogModel
import org.linphone.utils.DialogUtils
import org.linphone.utils.Event
import org.linphone.utils.FileUtils
import org.linphone.utils.PendingAddContactVcard
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.linphone.contacts.NativeContactsSaver
import org.linphone.ui.main.contacts.viewmodel.ContactNewOrEditViewModel.SavePlan
import org.linphone.ui.main.contacts.viewmodel.ContactNewOrEditViewModel.StorageTarget

@UiThread
class NewContactFragment : GenericMainFragment() {
    companion object {
        private const val TAG = "[New Contact Fragment]"
    }

    private lateinit var binding: ContactNewOrEditFragmentBinding

    private lateinit var viewModel: ContactNewOrEditViewModel

    private val backPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            showAbortConfirmationDialogIfPendingChanges()
        }
    }

    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            Log.i("$TAG Picture picked [$uri]")
            val localFileName = FileUtils.getFileStorageCacheDir(
                ContactNewOrEditViewModel.TEMP_PICTURE_NAME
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

    /** When non-null we already saved the contact and still owe the write into the system address book. */
    private var pendingSavePlan: SavePlan? = null
    private var pendingNativeAccountPicker = false
    private var nativeAccountDialogChosen = false

    private val contactsPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val plan = pendingSavePlan
        if (plan != null) {
            pendingSavePlan = null
            if (grants[Manifest.permission.WRITE_CONTACTS] == true) {
                performNativeSaveAndBack(plan)
            } else {
                showNativeSaveSkippedAndGoBack()
            }
            return@registerForActivityResult
        }
        if (pendingNativeAccountPicker) {
            pendingNativeAccountPicker = false
            val writeGranted = grants[Manifest.permission.WRITE_CONTACTS] == true
            val accountsGranted = grants[Manifest.permission.GET_ACCOUNTS] == true
            if (writeGranted && accountsGranted) {
                showNativeAccountPicker()
            } else {
                viewModel.clearNativeAccountChoice()
                binding.nativeSaveSwitch?.isChecked = false
                (requireActivity() as GenericActivity).showRedToast(
                    getString(R.string.contact_native_accounts_unavailable_toast),
                    R.drawable.warning_circle
                )
            }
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
        super.onViewCreated(view, savedInstanceState)

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            backPressedCallback
        )

        binding.lifecycleOwner = viewLifecycleOwner

        viewModel = ViewModelProvider(this)[ContactNewOrEditViewModel::class.java]
        binding.viewModel = viewModel
        observeToastEvents(viewModel)

        val addressToAdd = sharedViewModel.sipAddressToAddToNewContact
        if (addressToAdd.isNotEmpty()) {
            Log.i("$TAG Pre-filling new contact form with SIP address [$addressToAdd]")
            sharedViewModel.sipAddressToAddToNewContact = ""

            coreContext.postOnCoreThread {
                viewModel.addSipAddress(addressToAdd)
            }
        }

        viewModel.findFriendByRefKey("")

        val vCardFilePath = PendingAddContactVcard.take()
        if (!vCardFilePath.isNullOrEmpty()) {
            Log.i("$TAG Pre-filling new contact form from vCard file [$vCardFilePath]")
            viewModel.prefillFromVCard(vCardFilePath)
        }

        binding.setBackClickListener {
            showAbortConfirmationDialogIfPendingChanges()
        }

        binding.setPickImageClickListener {
            pickImage()
        }

        binding.setDeleteImageClickListener {
            viewModel.picturePath.value = ""
        }

        // Explicit "save to phone contacts" opt-in (only shown when creating a new contact).
        binding.nativeSaveSwitch?.isChecked = viewModel.saveToNativeAddressBook.value == true
        binding.nativeSaveSwitch?.setOnCheckedChangeListener { _, checked ->
            // This switch is the single source of truth for the opt-in flag: without
            // two-way data binding we must update the LiveData ourselves, otherwise
            // the save flow would never take the native-address-book branch.
            viewModel.saveToNativeAddressBook.value = checked
            if (checked) {
                if (!viewModel.isNativeTargetSelected()) {
                    requestNativeAccountPicker()
                }
            } else {
                viewModel.clearNativeAccountChoice()
            }
        }

        viewModel.saveChangesEvent.observe(viewLifecycleOwner) {
            it.consume { plan ->
                when {
                    plan.target == StorageTarget.NATIVE -> {
                        Log.i("$TAG Save goes into the system address book only (no local copy)")
                        pendingSavePlan = plan
                        if (ContextCompat.checkSelfPermission(
                                requireContext(),
                                Manifest.permission.WRITE_CONTACTS
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            contactsPermissionsLauncher.launch(arrayOf(Manifest.permission.WRITE_CONTACTS))
                        } else {
                            performNativeSaveAndBack(plan)
                        }
                    }
                    plan.localFriendRefKey.isEmpty() -> {
                        (requireActivity() as GenericActivity).showRedToast(
                            getString(R.string.contact_editor_error_saving_contact_toast),
                            R.drawable.warning_circle
                        )
                    }
                    else -> {
                        goBackAfterSaved(plan.localFriendRefKey, showSavedToast = true)
                    }
                }
            }
        }

        viewModel.friendFoundEvent.observe(viewLifecycleOwner) {
            it.consume {
                binding.sipAddresses.removeAllViews()
                for (items in viewModel.sipAddresses) {
                    addCell(items)
                }
                binding.phoneNumbers.removeAllViews()
                for (items in viewModel.phoneNumbers) {
                    addCell(items)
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

    /** Ensures WRITE_CONTACTS + GET_ACCOUNTS, then opens the native-account picker. */
    private fun requestNativeAccountPicker() {
        val context = requireContext()
        val writeGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        val accountsGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.GET_ACCOUNTS
        ) == PackageManager.PERMISSION_GRANTED
        if (writeGranted && accountsGranted) {
            showNativeAccountPicker()
            return
        }
        pendingNativeAccountPicker = true
        val permissions = arrayListOf<String>()
        if (!writeGranted) permissions.add(Manifest.permission.WRITE_CONTACTS)
        if (!accountsGranted) permissions.add(Manifest.permission.GET_ACCOUNTS)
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
                    binding.nativeSaveSwitch?.isChecked = false
                }
            }
            .show()
    }

    /** Writes the contact into the system address book (update when it already exists, insert otherwise). */
    private fun performNativeSaveAndBack(plan: SavePlan) {
        val context = requireContext()
        val data = viewModel.buildNativeContactToSave()
        if (data == null) {
            Log.e("$TAG Nothing to write into the system address book, contact kept in the app only")
            goBackAfterSaved(plan.localFriendRefKey, showSavedToast = true)
            return
        }
        val account = viewModel.nativeTargetAccountForSave()
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                val rawContactId = NativeContactsSaver.findRawContactId(
                    context,
                    null,
                    data.sipAddresses,
                    data.phoneNumbers.map { it.first }
                )
                if (rawContactId != null) {
                    Log.i("$TAG Contact already exists in the system address book [rawContactId=$rawContactId], updating it")
                    NativeContactsSaver.updateContact(context, rawContactId, data)
                } else {
                    NativeContactsSaver.insertContact(context, account, data)
                }
            }
            if (saved) {
                (requireActivity() as GenericActivity).showGreenToast(
                    getString(R.string.contact_native_saved_toast),
                    R.drawable.info
                )
                reloadNativeContacts()
                goBackAfterSaved("", showSavedToast = false)
            } else {
                (requireActivity() as GenericActivity).showRedToast(
                    getString(R.string.contact_native_failed_toast),
                    R.drawable.warning_circle
                )
                goBackAfterSaved("", showSavedToast = false)
            }
        }
    }

    private fun showNativeSaveSkippedAndGoBack() {
        (requireActivity() as GenericActivity).showRedToast(
            getString(R.string.contact_native_permission_denied_toast),
            R.drawable.warning_circle
        )
        goBackAfterSaved("", showSavedToast = false)
    }

    /** Re-imports the system address book so the saved contact appears without restarting the app. */
    private fun reloadNativeContacts() {
        try {
            coreContext.contactsManager.loadContacts(requireActivity() as MainActivity)
        } catch (e: Exception) {
            Log.e("$TAG Failed to reload the system address book: $e")
        }
    }

    private fun goBackAfterSaved(refKey: String, showSavedToast: Boolean) {
        backPressedCallback.isEnabled = false
        if (refKey.isNotEmpty()) {
            sharedViewModel.showContactEvent.value = Event(refKey)
        }
        if (showSavedToast) {
            (requireActivity() as GenericActivity).showGreenToast(
                getString(R.string.contact_editor_saved_contact_toast),
                R.drawable.info
            )
        }
        findNavController().popBackStack()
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
}
