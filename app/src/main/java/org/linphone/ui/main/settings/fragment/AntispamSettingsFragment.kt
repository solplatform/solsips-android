/*
 * Copyright (c) 2026 XMobile
 *
 * Per-account anti-spam settings screen (entry: Account settings -> "Защита от спама").
 */
package org.linphone.ui.main.settings.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import org.linphone.core.tools.Log
import org.linphone.databinding.AntispamSettingsFragmentBinding
import org.linphone.ui.main.fragment.GenericMainFragment
import org.linphone.ui.main.settings.viewmodel.AntispamSettingsViewModel

class AntispamSettingsFragment : GenericMainFragment() {
    companion object {
        private const val TAG = "[Antispam Settings Fragment]"
    }

    private lateinit var binding: AntispamSettingsFragmentBinding
    private val args: AntispamSettingsFragmentArgs by navArgs()
    private lateinit var viewModel: AntispamSettingsViewModel

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = AntispamSettingsFragmentBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.lifecycleOwner = viewLifecycleOwner

        val identity = args.accountIdentity
        viewModel = ViewModelProvider(
            this,
            AntispamSettingsViewModel.Factory(requireNotNull(activity).application, identity)
        )[AntispamSettingsViewModel::class.java]
        binding.viewModel = viewModel

        binding.setBackClickListener {
            goBack()
        }
    }

    override fun onPause() {
        super.onPause()
        Log.d("$TAG Saving anti-spam settings for [$args.accountIdentity]")
        if (this::viewModel.isInitialized) viewModel.save()
    }

    override fun goBack(): Boolean {
        return try {
            findNavController().popBackStack()
        } catch (ise: IllegalStateException) {
            Log.e("$TAG Can't go back popping back stack: $ise")
            false
        }
    }
}
