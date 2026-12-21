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
package org.linphone.ui.main.fragment

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.UiThread
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.R
import org.linphone.core.Core
import org.linphone.core.MediaEncryption
import org.linphone.core.tools.Log
import org.linphone.databinding.DrawerMenuBinding
import org.linphone.ui.assistant.AssistantActivity
import org.linphone.ui.main.MainActivity
import org.linphone.ui.main.settings.fragment.AccountProfileFragmentDirections
import org.linphone.ui.main.viewmodel.DrawerMenuViewModel
import org.linphone.utils.AppUtils
import androidx.core.net.toUri

@UiThread
class DrawerMenuFragment : GenericMainFragment() {
    companion object {
        private const val TAG = "[Drawer Menu Fragment]"
    }

    private lateinit var binding: DrawerMenuBinding

    private lateinit var viewModel: DrawerMenuViewModel

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = DrawerMenuBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        viewModel = requireActivity().run {
            ViewModelProvider(this)[DrawerMenuViewModel::class.java]
        }

        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = viewModel
        observeToastEvents(viewModel)

        binding.setSettingsClickedListener {
            val navController = (requireActivity() as MainActivity).findNavController()
            navController.navigate(R.id.action_global_settingsFragment)
            (requireActivity() as MainActivity).closeDrawerMenu()
        }

        binding.setTranslationSettingsClickedListener {
            val navController = (requireActivity() as MainActivity).findNavController()
            navController.navigate(R.id.action_global_settingsTranslationFragment)
            (requireActivity() as MainActivity).closeDrawerMenu()
        }

        binding.setMediaEncryptionClickedListener {
            showMediaEncryptionPicker()
        }

        binding.setAdminClickedListener {
            val navController = (requireActivity() as MainActivity).findNavController()
            navController.navigate(R.id.action_global_adminFragment)
            (requireActivity() as MainActivity).closeDrawerMenu()
        }

        binding.setRecordingsClickListener {
            val navController = (requireActivity() as MainActivity).findNavController()
            navController.navigate(R.id.action_global_recordingsListFragment)
            (requireActivity() as MainActivity).closeDrawerMenu()
        }

        binding.setBlacklistClickedListener {
            val navController = (requireActivity() as MainActivity).findNavController()
            navController.navigate(R.id.action_global_blacklistFragment)
            (requireActivity() as MainActivity).closeDrawerMenu()
        }

        binding.setPromoClickedListener {
            val navController = (requireActivity() as MainActivity).findNavController()
            navController.navigate(R.id.action_global_promoFragment)
            (requireActivity() as MainActivity).closeDrawerMenu()
        }

        binding.setHelpClickedListener {
            val navController = (requireActivity() as MainActivity).findNavController()
            navController.navigate(R.id.action_global_helpFragment)
            (requireActivity() as MainActivity).closeDrawerMenu()
        }

        binding.setQuitClickedListener {
            coreContext.stopKeepAliveService()

            coreContext.postOnCoreThread {
                Log.i("$TAG Stopping Core Context")
                coreContext.quitSafely()
            }

            Log.i("$TAG Quitting app")
            requireActivity().finishAndRemoveTask()
        }

        viewModel.startAssistantEvent.observe(viewLifecycleOwner) {
            it.consume {
                startActivity(Intent(requireActivity(), AssistantActivity::class.java))
                (requireActivity() as MainActivity).closeDrawerMenu()
            }
        }

        viewModel.closeDrawerEvent.observe(viewLifecycleOwner) {
            it.consume {
                (requireActivity() as MainActivity).closeDrawerMenu()
            }
        }

        viewModel.openAccountProfileEvent.observe(viewLifecycleOwner) {
            it.consume { model ->
                val navController = (requireActivity() as MainActivity).findNavController()
                val action = AccountProfileFragmentDirections.actionGlobalAccountProfileFragment(
                    model.identity
                )
                Log.i("$TAG Going to account [${model.identity}] profile")
                navController.navigate(action)
                (requireActivity() as MainActivity).closeDrawerMenu()
            }
        }

        viewModel.defaultAccountChangedEvent.observe(viewLifecycleOwner) {
            it.consume { identity ->
                Log.w(
                    "$TAG Default account has changed, now is [$identity], closing side menu in 500ms"
                )

                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        delay(500)
                        withContext(Dispatchers.Main) {
                            (requireActivity() as MainActivity).closeDrawerMenu()
                        }
                    }
                }
            }
        }

        viewModel.openLinkInBrowserEvent.observe(viewLifecycleOwner) {
            it.consume { link ->
                try {
                    val browserIntent = Intent(Intent.ACTION_VIEW, link.toUri())
                    startActivity(browserIntent)
                } catch (ise: IllegalStateException) {
                    Log.e(
                        "$TAG Can't start ACTION_VIEW intent for URL [$link], IllegalStateException: $ise"
                    )
                } catch (anfe: ActivityNotFoundException) {
                    Log.e(
                        "$TAG Can't start ACTION_VIEW intent for URL [$link], ActivityNotFoundException: $anfe"
                    )
                } catch (e: Exception) {
                    Log.e(
                        "$TAG Can't start ACTION_VIEW intent for URL [$link]: $e"
                    )
                }
            }
        }

        sharedViewModel.refreshDrawerMenuAccountsListEvent.observe(viewLifecycleOwner) {
            it.consume { recreate ->
                if (recreate) {
                    viewModel.updateAccountsList()
                } else {
                    viewModel.refreshAccountsNotificationsCount()
                }
            }
        }

        sharedViewModel.refreshDrawerMenuQuitButtonEvent.observe(viewLifecycleOwner) {
            it.consume {
                coreContext.postOnCoreThread {
                    viewModel.checkIfKeepAliveServiceIsEnabled()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshMediaEncryptionLabel()
    }

    private fun refreshMediaEncryptionLabel() {
        coreContext.postOnCoreThread { core ->
            val label = mediaEncryptionLabel(core, core.mediaEncryption)
            val title = AppUtils.getString(R.string.settings_advanced_media_encryption_title)
            coreContext.postOnMainThread {
                if (isAdded) {
                    binding.mediaEncryption.text = "$title · $label"
                }
            }
        }
    }

    private fun showMediaEncryptionPicker() {
        coreContext.postOnCoreThread { core ->
            val current = core.mediaEncryption
            val labels = mutableListOf<String>()
            val values = mutableListOf<MediaEncryption>()
            var checkedIndex = -1
            var index = 0
            for (encryption in MediaEncryption.entries) {
                if (!core.isMediaEncryptionSupported(encryption)) continue
                labels.add(mediaEncryptionLabel(core, encryption))
                values.add(encryption)
                if (encryption == current) checkedIndex = index
                index++
            }

            coreContext.postOnMainThread {
                if (!isAdded) return@postOnMainThread
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.settings_advanced_media_encryption_title)
                    .setSingleChoiceItems(labels.toTypedArray(), checkedIndex) { dialog, which ->
                        val selected = values[which]
                        dialog.dismiss()
                        setMediaEncryption(selected)
                    }
                    .setNegativeButton(R.string.dialog_cancel, null)
                    .show()
            }
        }
    }

    private fun setMediaEncryption(encryption: MediaEncryption) {
        coreContext.postOnCoreThread { core ->
            core.mediaEncryption = encryption
            if (encryption == MediaEncryption.None) {
                core.isMediaEncryptionMandatory = false
            }
        }
        refreshMediaEncryptionLabel()
    }

    private fun mediaEncryptionLabel(core: Core, encryption: MediaEncryption): String {
        return if (encryption == MediaEncryption.ZRTP && core.postQuantumAvailable) {
            AppUtils.getString(R.string.call_stats_media_encryption_zrtp_post_quantum)
        } else {
            encryption.toString()
        }
    }
}
