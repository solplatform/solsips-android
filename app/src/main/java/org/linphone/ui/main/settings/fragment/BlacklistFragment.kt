/*
 * Copyright (c) 2026 XMobile
 *
 * Blacklist editor: list entries for the current account, add manually, remove.
 */
package org.linphone.ui.main.settings.fragment

import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import org.linphone.core.tools.Log
import org.linphone.databinding.BlacklistFragmentBinding
import org.linphone.ui.main.fragment.GenericMainFragment
import org.linphone.ui.main.settings.viewmodel.BlacklistViewModel

class BlacklistFragment : GenericMainFragment() {
    companion object {
        private const val TAG = "[Blacklist Fragment]"
    }

    private lateinit var binding: BlacklistFragmentBinding
    private val args: BlacklistFragmentArgs by navArgs()
    private lateinit var viewModel: BlacklistViewModel

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = BlacklistFragmentBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.lifecycleOwner = viewLifecycleOwner

        viewModel = ViewModelProvider(
            this,
            BlacklistViewModel.Factory(requireNotNull(activity).application, args.accountIdentity)
        )[BlacklistViewModel::class.java]

        binding.setBackClickListener {
            goBack()
        }
        binding.addBlacklistEntry.setOnClickListener {
            showAddDialog()
        }

        viewModel.entries.observe(viewLifecycleOwner) { entries ->
            renderEntries(entries)
        }
    }

    private fun renderEntries(entries: List<String>) {
        binding.blacklistContainer.removeAllViews()
        binding.blacklistContainer.visibility =
            if (entries.isEmpty()) View.GONE else View.VISIBLE
        binding.emptyBlacklist.visibility =
            if (entries.isEmpty()) View.VISIBLE else View.GONE

        for (value in entries) {
            val row = LinearLayout(requireContext())
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = android.view.Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            row.layoutParams = lp

            val label = TextView(requireContext())
            label.text = value
            label.textSize = 14f
            label.setPadding(0, dp(6), dp(8), dp(6))
            label.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

            val remove = TextView(requireContext())
            remove.text = getString(org.linphone.R.string.blacklist_remove_action)
            remove.setTextColor(android.graphics.Color.parseColor("#FFC5221F"))
            remove.textSize = 13f
            remove.setPadding(dp(8), dp(6), 0, dp(6))
            remove.setOnClickListener {
                Log.i("$TAG Removing [$value] from blacklist")
                viewModel.remove(value)
            }
            remove.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )

            row.addView(label)
            row.addView(remove)
            binding.blacklistContainer.addView(row)
        }
    }

    private fun showAddDialog() {
        val input = EditText(requireContext())
        input.hint = getString(org.linphone.R.string.blacklist_add_hint)
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(org.linphone.R.string.blacklist_add_title)
            .setView(input)
            .setPositiveButton(requireContext().getString(android.R.string.ok)) { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotEmpty()) {
                    Log.i("$TAG Adding [$value] to blacklist")
                    viewModel.add(value)
                }
            }
            .setNegativeButton(requireContext().getString(android.R.string.cancel), null)
            .create()
        dialog.show()
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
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
