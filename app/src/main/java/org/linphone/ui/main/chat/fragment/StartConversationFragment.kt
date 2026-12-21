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
package org.linphone.ui.main.chat.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.UiThread
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import org.linphone.R
import org.linphone.core.tools.Log
import org.linphone.databinding.StartChatFragmentBinding
import org.linphone.ui.GenericActivity
import org.linphone.ui.main.chat.viewmodel.StartConversationViewModel
import org.linphone.ui.main.fragment.GenericAddressPickerFragment
import org.linphone.ui.main.model.GroupSetOrEditSubjectDialogModel
import org.linphone.utils.DialogUtils
import org.linphone.utils.hideKeyboard

@UiThread
class StartConversationFragment : GenericAddressPickerFragment() {
    companion object {
        private const val TAG = "[Start Conversation Fragment]"
    }

    private lateinit var binding: StartChatFragmentBinding

    override lateinit var viewModel: StartConversationViewModel

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = StartChatFragmentBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        viewModel = ViewModelProvider(this)[StartConversationViewModel::class.java]

        postponeEnterTransition()
        super.onViewCreated(view, savedInstanceState)

        Log.i("$TAG onViewCreated: pendingPromoJson=${sharedViewModel.pendingPromoJson?.take(40) ?: "null"}, pendingAdsDestination=${sharedViewModel.pendingAdsDestination}")

        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = viewModel
        observeToastEvents(viewModel)

        binding.setBackClickListener {
            goBack()
        }

        binding.setAskForGroupConversationSubjectClickListener {
            showGroupConversationSubjectDialog()
        }

        setupRecyclerView(binding.contactsList)

        // Observer для chatRoomCreatedEvent — ДО sendToAdsDestination, иначе событие потеряется
        viewModel.chatRoomCreatedEvent.observe(viewLifecycleOwner) { event ->
            event.consume { conversationId ->
                val isPromoFlow = sharedViewModel.pendingPromoJson != null

                Log.i(
                    "$TAG chatRoomCreated id=$conversationId isPromoFlow=$isPromoFlow " +
                        "displayedChatRoom=${sharedViewModel.displayedChatRoom != null}"
                )

                // Переносим только что созданный чат в sharedViewModel —
                // это позволит ConversationFragment открыть его без поиска по Core
                viewModel.pendingCreatedChatRoom?.let { room ->
                    sharedViewModel.displayedChatRoom = room
                    Log.i("$TAG Transferred created chat room to sharedViewModel.displayedChatRoom")
                }

                // destination больше не нужен
                sharedViewModel.pendingAdsDestination = null

                // pendingPromoJson НЕ чистим здесь:
                // его вставит ConversationFragment в input.

                // Переходим на ConversationsListFragment — он откроет чат в onResume
                Log.i("NAV_FLOW", ">>> [3] Navigating to ConversationsListFragment")
                findNavController().navigate(R.id.action_global_conversationsListFragment)
                // Обновляем список бесед — SDK не показывает новый чат автоматически
                try {
                    val navHost = requireActivity().supportFragmentManager
                        .findFragmentById(R.id.chat_nav_container) as? androidx.navigation.fragment.NavHostFragment
                    val convListFragment = navHost?.childFragmentManager?.fragments?.firstOrNull() as? org.linphone.ui.main.chat.fragment.ConversationsListFragment
                    convListFragment?.getChatListViewModel()?.filter()
                    Log.i("NAV_FLOW", ">>> [3.1] Chat list refreshed")
                } catch (e: Exception) {
                    Log.e("NAV_FLOW", ">>> [3.2] Failed to refresh chat list: ${e.message}", e)
                }
                Log.i("NAV_FLOW", ">>> [4] Done")
            }
        }

        // Если есть pendingAdsDestination — сразу отправляем на ads@ БЕЗ выбора контакта
        if (sharedViewModel.pendingAdsDestination != null) {
            Log.i("$TAG >>> [1] Ads flow: pendingAdsDestination=${sharedViewModel.pendingAdsDestination}, pendingPromoJson=${sharedViewModel.pendingPromoJson?.take(40) ?: "null"}")
            val destination = sharedViewModel.pendingAdsDestination!!
            sharedViewModel.pendingAdsDestination = null
            viewModel.sendToAdsDestination(destination)
            Log.i("$TAG >>> [2] sendToAdsDestination called")
        } else {
            Log.i("$TAG >>> [1] Normal flow: checking contacts list")

            viewModel.modelsList.observe(
                viewLifecycleOwner
            ) {
                Log.i("$TAG Contacts & suggestions list is ready with [${it.size}] items")
                adapter.submitList(it)

                attachAdapter()

                (view.parent as? ViewGroup)?.doOnPreDraw {
                    startPostponedEnterTransition()
                }
            }
        }

        viewModel.defaultAccountChangedEvent.observe(viewLifecycleOwner) {
            it.consume {
                viewModel.updateGroupChatButtonVisibility()
            }
        }
    }

    private fun showGroupConversationSubjectDialog() {
        val model = GroupSetOrEditSubjectDialogModel("", isGroupConversation = true)

        val dialog = DialogUtils.getSetOrEditGroupSubjectDialog(
            requireContext(),
            viewLifecycleOwner,
            model
        )

        model.dismissEvent.observe(viewLifecycleOwner) {
            it.consume {
                Log.i("$TAG Set conversation subject cancelled")
                dialog.dismiss()
            }
        }

        model.confirmEvent.observe(viewLifecycleOwner) {
            it.consume { newSubject ->
                if (newSubject.isNotEmpty()) {
                    Log.i(
                        "$TAG Conversation subject has been set to [$newSubject]"
                    )
                    viewModel.subject.value = newSubject
                    viewModel.createGroupChatRoom()

                    dialog.currentFocus?.hideKeyboard()
                    dialog.dismiss()
                } else {
                    val message = getString(R.string.conversation_invalid_empty_subject_toast)
                    val icon = R.drawable.warning_circle
                    (requireActivity() as GenericActivity).showRedToast(message, icon)
                }
            }
        }

        Log.i("$TAG Showing dialog to set conversation subject")
        dialog.show()
    }
}
