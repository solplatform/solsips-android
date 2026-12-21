/*
 * Copyright (c) 2026 XMobile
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
package org.linphone.ui.main.settings.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.annotation.UiThread
import androidx.lifecycle.ViewModelProvider
import org.linphone.R
import org.linphone.databinding.SettingsTranslationFragmentBinding
import org.linphone.ui.main.fragment.GenericMainFragment
import org.linphone.ui.main.settings.viewmodel.SettingsTranslationViewModel

/**
 * Real time voice translation settings (Pinch): API key, languages, voice and how much of the
 * original voice is kept next to the translation. See docs/PINCH_TRANSLATION.md.
 */
@UiThread
class SettingsTranslationFragment : GenericMainFragment() {
    private lateinit var binding: SettingsTranslationFragmentBinding

    private lateinit var viewModel: SettingsTranslationViewModel

    private val sourceLanguageDropdownListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            viewModel.setSourceLanguage(position)
        }

        override fun onNothingSelected(parent: AdapterView<*>?) {
        }
    }

    private val targetLanguageDropdownListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            viewModel.setTargetLanguage(position)
        }

        override fun onNothingSelected(parent: AdapterView<*>?) {
        }
    }

    private val voiceDropdownListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            viewModel.setVoice(position)
        }

        override fun onNothingSelected(parent: AdapterView<*>?) {
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = SettingsTranslationFragmentBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        postponeEnterTransition()
        super.onViewCreated(view, savedInstanceState)

        viewModel = ViewModelProvider(this)[SettingsTranslationViewModel::class.java]

        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = viewModel
        observeToastEvents(viewModel)

        binding.setBackClickListener {
            goBack()
        }

        viewModel.sourceLanguageIndex.observe(viewLifecycleOwner) {
            setupSourceLanguagePicker()
        }

        viewModel.targetLanguageIndex.observe(viewLifecycleOwner) {
            setupTargetLanguagePicker()
        }

        // The voice library of Pinch arrives after the first screen setup, so the dropdown is rebuilt
        // every time the list changes.
        viewModel.voiceListVersion.observe(viewLifecycleOwner) {
            setupVoicePicker()
        }

        startPostponedEnterTransition()
    }

    override fun onPause() {
        viewModel.updateApiKey()
        viewModel.updateOriginalVoiceMix(binding.originalVoiceMix.text.toString())

        super.onPause()
    }

    private fun setupSourceLanguagePicker() {
        val index = viewModel.sourceLanguageIndex.value ?: return
        val adapter = ArrayAdapter(
            requireContext(),
            R.layout.drop_down_item,
            viewModel.sourceLanguageLabels
        )
        adapter.setDropDownViewResource(R.layout.generic_dropdown_cell)
        binding.sourceLanguage.adapter = adapter
        binding.sourceLanguage.onItemSelectedListener = sourceLanguageDropdownListener
        binding.sourceLanguage.setSelection(index)
    }

    private fun setupTargetLanguagePicker() {
        val index = viewModel.targetLanguageIndex.value ?: return
        val adapter = ArrayAdapter(
            requireContext(),
            R.layout.drop_down_item,
            viewModel.targetLanguageLabels
        )
        adapter.setDropDownViewResource(R.layout.generic_dropdown_cell)
        binding.targetLanguage.adapter = adapter
        binding.targetLanguage.onItemSelectedListener = targetLanguageDropdownListener
        binding.targetLanguage.setSelection(index)
    }

    private fun setupVoicePicker() {
        val index = viewModel.voiceIndex.value ?: return
        val adapter = ArrayAdapter(
            requireContext(),
            R.layout.drop_down_item,
            viewModel.voiceLabels
        )
        adapter.setDropDownViewResource(R.layout.generic_dropdown_cell)
        binding.voiceId.adapter = adapter
        binding.voiceId.onItemSelectedListener = voiceDropdownListener
        binding.voiceId.setSelection(index)
    }
}
