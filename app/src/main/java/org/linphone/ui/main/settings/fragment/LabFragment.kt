/*
 * Copyright (c) 2026 XMobile
 * Lab (Developer options) screen fragment.
 * Only reachable from the drawer while Android "Developer options" are enabled.
 */
package org.linphone.ui.main.settings.fragment

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.UiThread
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import org.linphone.R
import org.linphone.databinding.LabFragmentBinding
import org.linphone.ui.main.fragment.GenericMainFragment
import org.linphone.ui.main.settings.viewmodel.LabViewModel
import org.linphone.utils.DozeShellController

@UiThread
class LabFragment : GenericMainFragment() {
    private lateinit var binding: LabFragmentBinding
    private lateinit var viewModel: LabViewModel

    private val requestBattery =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            viewModel.refreshStatus(requireContext())
        }

    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            viewModel.refreshStatus(requireContext())
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        binding = LabFragmentBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        postponeEnterTransition()
        super.onViewCreated(view, savedInstanceState)

        viewModel = ViewModelProvider(this)[LabViewModel::class.java]
        viewModel.initialize(requireContext())

        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = viewModel
        observeToastEvents(viewModel)

        binding.setBackClickListener { goBack() }
        binding.setGrantBatteryClickListener { requestBatteryOptimization() }
        binding.setGrantNotificationsClickListener { requestNotificationsPermission() }
        binding.setOpenDeveloperOptionsClickListener { openDeveloperOptions() }
        binding.setApplyDozeClickListener { viewModel.applyDozeAll() }
        binding.setCopyCommandsClickListener { copyDozeCommands() }

        startPostponedEnterTransition()
    }

    override fun onResume() {
        super.onResume()
        if (::viewModel.isInitialized) viewModel.refreshStatus(requireContext())
    }

    private fun requestBatteryOptimization() {
        val context = requireContext()
        val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (pm.isIgnoringBatteryOptimizations(context.packageName)) {
            // Already granted: give visual feedback instead of doing nothing.
            android.widget.Toast.makeText(
                context,
                R.string.lab_battery_already_granted_toast,
                android.widget.Toast.LENGTH_SHORT
            ).show()
            viewModel.refreshStatus(context)
            return
        }
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        try {
            requestBattery.launch(intent)
        } catch (e: Exception) {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun requestNotificationsPermission() {
        val context = requireContext()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.refreshStatus(context)
        }
    }

    private fun openDeveloperOptions() {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            .onFailure { runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    /**
     * Fallback when Shizuku is not running on the device: copy the exact command batch
     * from build-install-debug.ps1 (without adb prefix) for aShell You / LADB / adb shell.
     */
    private fun copyDozeCommands() {
        val context = requireContext()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("xmobile-adb-shell", DozeShellController.copyBlock()))
        android.widget.Toast.makeText(context, R.string.lab_doze_copy_toast, android.widget.Toast.LENGTH_LONG).show()
    }
}
