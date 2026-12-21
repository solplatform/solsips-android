package org.linphone.ui.main.admin.fragment

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import androidx.annotation.UiThread
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.core.BrandConfig
import org.linphone.core.tools.Log
import org.linphone.databinding.AdminFragmentBinding
import org.linphone.ui.main.admin.adapter.AdminAccountsAdapter
import org.linphone.ui.main.admin.model.AdminAccountModel
import org.linphone.ui.main.admin.viewmodel.AdminViewModel
import org.linphone.ui.main.fragment.GenericMainFragment
import org.linphone.utils.Event
import org.linphone.utils.QrCodeUtils

@UiThread
class AdminFragment : GenericMainFragment() {
    companion object {
        private const val TAG = "[Admin Fragment]"

        /** QR image size on screen, generated to the exact pixel size so modules stay crisp. */
        private const val QR_CODE_SIZE_DP = 240

        /** Never generate a smaller QR code, module scaling on low density screens would blur it. */
        private const val QR_CODE_MIN_SIZE_PX = 480
    }

    private lateinit var binding: AdminFragmentBinding
    private lateinit var viewModel: AdminViewModel
    private lateinit var accountsAdapter: AdminAccountsAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = AdminFragmentBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel = ViewModelProvider(this)[AdminViewModel::class.java]
        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = viewModel
        observeToastEvents(viewModel)

        accountsAdapter = AdminAccountsAdapter(
            onOpen = { model -> viewModel.openChild(model.account) },
            onContact = { model -> openInAddressBook(model) },
            onEdit = { model -> showEditDialog(model) },
            onDelete = { model -> confirmDelete(model) },
            onShare = { model -> showShareDialog(model) }
        )
        binding.accountsList.layoutManager = LinearLayoutManager(requireContext())
        binding.accountsList.adapter = accountsAdapter
        viewModel.accounts.observe(viewLifecycleOwner) { list ->
            accountsAdapter.submitList(list)
        }

        binding.newCanGrantAdminCreate.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                binding.newCanCreateAdmins.isChecked = true
            }
        }
        binding.newCanCreateAdmins.setOnCheckedChangeListener { _, checked ->
            if (!checked) {
                binding.newCanGrantAdminCreate.isChecked = false
            }
        }
        binding.newQuotaUnlimited.setOnCheckedChangeListener { _, checked ->
            binding.newSubscriberQuotaLayout.isEnabled = !checked
            binding.newSubscriberQuota.isEnabled = !checked
            if (checked) {
                binding.newSubscriberQuota.setText("")
            }
        }
        viewModel.canGrantUnlimitedQuota.observe(viewLifecycleOwner) { canUnlimited ->
            val hint = if (canUnlimited == true) {
                R.string.admin_quota_hint
            } else {
                R.string.admin_quota_hint_required
            }
            binding.newSubscriberQuotaLayout.setHint(hint)
            if (canUnlimited != true) {
                binding.newQuotaUnlimited.isChecked = false
                binding.newSubscriberQuotaLayout.isEnabled = true
                binding.newSubscriberQuota.isEnabled = true
            }
        }

        binding.setBackClickListener {
            goBack()
        }
        binding.setRefreshClickListener {
            viewModel.refresh()
        }
        binding.setCreateSubscriberClickListener {
            viewModel.createSubscriber(
                binding.newLogin.text?.toString().orEmpty(),
                binding.newPassword.text?.toString().orEmpty(),
                comment = binding.newComment.text?.toString().orEmpty()
            )
        }
        binding.generatePassword.setOnClickListener {
            binding.newPassword.setText(org.linphone.utils.MemorablePassword.generate())
        }
        binding.setCreateAdminClickListener {
            val unlimited = viewModel.canGrantUnlimitedQuota.value == true &&
                binding.newQuotaUnlimited.isChecked
            val quota = if (unlimited) null else parseQuota(binding.newSubscriberQuota.text?.toString())
            viewModel.createAdmin(
                binding.newLogin.text?.toString().orEmpty(),
                binding.newPassword.text?.toString().orEmpty(),
                canCreateAdmins = binding.newCanCreateAdmins.isChecked,
                canGrantAdminCreate = binding.newCanGrantAdminCreate.isChecked,
                subscriberQuota = quota,
                comment = binding.newComment.text?.toString().orEmpty()
            )
        }
        binding.setUpClickListener {
            viewModel.goUp()
        }

        viewModel.start()
    }

    override fun onResume() {
        super.onResume()
        if (::viewModel.isInitialized) {
            viewModel.refreshContactNames()
        }
    }

    private fun openInAddressBook(model: AdminAccountModel) {
        val nav = findNavController()
        if (nav.currentDestination?.id != R.id.adminFragment) {
            Log.w("$TAG Ignoring address book open: not on admin destination")
            return
        }
        if (model.contactExists && !model.friendRefKey.isNullOrEmpty()) {
            Log.i("$TAG Opening existing contact [${model.friendRefKey}] for [${model.identity}]")
            // Post before navigate so ContactsListFragment receives sticky LiveData on start.
            sharedViewModel.showContactEvent.value = Event(model.friendRefKey)
            nav.navigate(AdminFragmentDirections.actionAdminFragmentToContactsListFragment())
            return
        }
        if (corePreferences.disableAddContact) {
            viewModel.showRedToast(R.string.admin_contacts_add_disabled, R.drawable.warning_circle)
            return
        }
        Log.i("$TAG Opening new contact editor for [${model.sipUri}]")
        sharedViewModel.sipAddressToAddToNewContact = model.sipUri
        nav.navigate(AdminFragmentDirections.actionAdminFragmentToNewContactFragment())
    }

    private fun showShareDialog(model: AdminAccountModel) {
        val creds = viewModel.shareCredentialsFor(model.identity)
            ?: viewModel.shareCredentialsFor("${model.account.login}@${model.account.domain}")

        val dialogView = layoutInflater.inflate(R.layout.admin_share_dialog, null)
        val messageView = dialogView.findViewById<EditText>(R.id.share_message)
        val passwordHint = dialogView.findViewById<androidx.appcompat.widget.AppCompatTextView>(
            R.id.share_password_hint
        )
        val qrButton = dialogView.findViewById<androidx.appcompat.widget.AppCompatTextView>(
            R.id.share_qr
        )
        val helpButton = dialogView.findViewById<ImageView>(R.id.share_help)

        // The server never returns an existing password: it is only known when it was created or
        // changed in the Admin screen during this app session. The share action stays available
        // anyway, the password line then holds a placeholder instead of hiding everything.
        if (creds == null) {
            Log.i(
                "$TAG No password known this session for [${model.identity}], sharing with a placeholder"
            )
            passwordHint.visibility = View.VISIBLE
        } else {
            passwordHint.visibility = View.GONE
        }
        messageView.setText(
            getString(
                R.string.admin_share_message_fmt,
                BrandConfig.updatePageUrl,
                creds?.login ?: model.account.login,
                creds?.password ?: getString(R.string.admin_share_password_placeholder),
                creds?.domain ?: model.account.domain
            )
        )

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.admin_share)
            .setView(dialogView)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setNeutralButton(R.string.admin_share_copy, null)
            .setPositiveButton(R.string.admin_share, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = messageView.text?.toString().orEmpty()
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                startActivity(Intent.createChooser(send, getString(R.string.admin_share)))
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val text = messageView.text?.toString().orEmpty()
                val cm = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("admin_share", text))
                viewModel.showFormattedGreenToast(
                    getString(R.string.admin_share_copied),
                    R.drawable.check
                )
                dialog.dismiss()
            }
            qrButton.setOnClickListener {
                showQrCodeDialog(
                    identity = model.identity,
                    text = messageView.text?.toString().orEmpty()
                )
            }
            helpButton.setOnClickListener {
                showShareHelpDialog()
            }
        }
        dialog.show()
    }

    /**
     * Explains the password model in a dedicated window (the share dialog itself stays compact):
     * passwords are only known for accounts created or changed in this app session, and the QR code
     * is meant to be scanned by the other phone's camera.
     */
    private fun showShareHelpDialog() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.admin_share_help_title)
            .setMessage(R.string.admin_share_help_message)
            .setPositiveButton(R.string.dialog_close, null)
            .show()
    }

    /**
     * Shows the very same text as a QR code: a person standing nearby scans it with a camera and
     * gets the app download link and the registration data without any messenger in between.
     */
    private fun showQrCodeDialog(identity: String, text: String) {
        val dialogView = layoutInflater.inflate(R.layout.admin_share_qr_dialog, null)
        val imageView = dialogView.findViewById<ImageView>(R.id.qr_image)
        dialogView.findViewById<androidx.appcompat.widget.AppCompatTextView>(R.id.qr_identity).text =
            identity
        dialogView.findViewById<ImageView>(R.id.qr_help).setOnClickListener {
            showShareHelpDialog()
        }

        val sizePx = (QR_CODE_SIZE_DP * resources.displayMetrics.density)
            .toInt()
            .coerceAtLeast(QR_CODE_MIN_SIZE_PX)
        viewLifecycleOwner.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.Default) { QrCodeUtils.generate(text, sizePx) }
            if (bitmap == null) {
                Log.e("$TAG Failed to render the QR code for [$identity]")
                viewModel.showRedToast(R.string.admin_share_qr_failed, R.drawable.warning_circle)
                return@launch
            }
            imageView.setImageBitmap(bitmap)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.admin_share_qr)
                .setView(dialogView)
                .setPositiveButton(R.string.dialog_close, null)
                .show()
        }
    }

    private fun parseQuota(raw: String?): Int? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return null
        return t.toIntOrNull()?.takeIf { it >= 0 }
    }

    private fun confirmDelete(model: AdminAccountModel) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.admin_delete_confirm_title)
            .setMessage(getString(R.string.admin_delete_confirm_message, model.displayName))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_delete) { _, _ ->
                viewModel.deleteAccount(model.account)
            }
            .show()
    }

    private fun showEditDialog(model: AdminAccountModel) {
        val dialogView = layoutInflater.inflate(R.layout.admin_edit_account_dialog, null)
        val identityView = dialogView.findViewById<androidx.appcompat.widget.AppCompatTextView>(R.id.edit_identity)
        val quotaStatus = dialogView.findViewById<androidx.appcompat.widget.AppCompatTextView>(R.id.edit_quota_status)
        val passwordView = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.edit_password)
        val generatePasswordView = dialogView.findViewById<androidx.appcompat.widget.AppCompatTextView>(R.id.edit_generate_password)
        generatePasswordView.setOnClickListener {
            passwordView.setText(org.linphone.utils.MemorablePassword.generate())
        }
        val commentView = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.edit_comment)
        val activatedSwitch = dialogView.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.edit_activated)
        val capsBox = dialogView.findViewById<View>(R.id.edit_admin_caps)
        val canCreateSwitch = dialogView.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.edit_can_create_admins)
        val canGrantSwitch = dialogView.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.edit_can_grant_admin_create)
        val quotaBox = dialogView.findViewById<View>(R.id.edit_quota_box)
        val quotaUnlimited = dialogView.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.edit_quota_unlimited)
        val quotaLayout = dialogView.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.edit_quota_layout)
        val quotaField = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.edit_subscriber_quota)

        identityView.text = model.displayName
        if (model.contactExists && model.displayName != model.identity) {
            identityView.text = "${model.displayName}\n${model.identity}"
        }
        commentView.setText(model.account.comment)
        activatedSwitch.isChecked = model.account.activated

        val isAdmin = model.account.role == "admin"
        val showCaps = isAdmin && viewModel.canGrantAdminCreate.value == true
        capsBox.visibility = if (showCaps) View.VISIBLE else View.GONE
        if (showCaps) {
            canCreateSwitch.isChecked = model.account.canCreateAdmins
            canGrantSwitch.isChecked = model.account.canGrantAdminCreate
            canGrantSwitch.setOnCheckedChangeListener { _, checked ->
                if (checked) canCreateSwitch.isChecked = true
            }
            canCreateSwitch.setOnCheckedChangeListener { _, checked ->
                if (!checked) canGrantSwitch.isChecked = false
            }
        }

        quotaBox.visibility = if (isAdmin) View.VISIBLE else View.GONE
        if (isAdmin) {
            quotaStatus.visibility = View.VISIBLE
            quotaStatus.text = AdminViewModel.formatQuotaLabel(
                requireContext(),
                model.account.subscriberCount,
                model.account.subscriberQuota,
                model.account.allocatedSubscriberQuota
            )
            val actorUnlimited = viewModel.canGrantUnlimitedQuota.value == true
            val wasUnlimited = model.account.subscriberQuota == null
            quotaUnlimited.visibility = if (actorUnlimited) View.VISIBLE else View.GONE
            if (actorUnlimited) {
                quotaUnlimited.isChecked = wasUnlimited
                quotaLayout.isEnabled = !wasUnlimited
                quotaField.isEnabled = !wasUnlimited
                if (!wasUnlimited) {
                    quotaField.setText(model.account.subscriberQuota.toString())
                }
                quotaUnlimited.setOnCheckedChangeListener { _, checked ->
                    quotaLayout.isEnabled = !checked
                    quotaField.isEnabled = !checked
                    if (checked) quotaField.setText("")
                }
            } else {
                quotaUnlimited.isChecked = false
                quotaLayout.isEnabled = true
                quotaField.isEnabled = true
                if (wasUnlimited) {
                    quotaLayout.hint = getString(R.string.admin_quota_hint_required)
                    quotaField.setText("")
                } else {
                    quotaField.setText(model.account.subscriberQuota.toString())
                }
            }
        }

        val dialog: AlertDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.admin_edit)
            .setView(dialogView)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.admin_save, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val actorUnlimited = viewModel.canGrantUnlimitedQuota.value == true
                val wasUnlimited = model.account.subscriberQuota == null
                val wantUnlimited = actorUnlimited && quotaUnlimited.isChecked
                val clearQuota = isAdmin && wantUnlimited
                val quota: Int? = when {
                    !isAdmin -> null
                    wantUnlimited -> null
                    else -> parseQuota(quotaField.text?.toString())
                }
                // Finite actor + already-unlimited child: omit quota unless a number is entered.
                val omitQuota = isAdmin && !actorUnlimited && wasUnlimited && quota == null
                // Only send subscriber_quota when it actually changes (avoids domain peak re-check).
                val quotaChanged = isAdmin && !clearQuota && !omitQuota &&
                    quota != null && quota != model.account.subscriberQuota
                viewModel.saveAccountEdit(
                    model.account,
                    passwordView.text?.toString(),
                    activatedSwitch.isChecked,
                    canCreateAdmins = if (showCaps) canCreateSwitch.isChecked else null,
                    canGrantAdminCreate = if (showCaps) canGrantSwitch.isChecked else null,
                    subscriberQuota = if (quotaChanged) quota else null,
                    clearQuota = clearQuota,
                    comment = commentView.text?.toString().orEmpty()
                )
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
