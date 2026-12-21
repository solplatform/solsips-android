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

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import androidx.annotation.UiThread
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.findNavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.R
import org.linphone.contacts.getListOfSipAddressesAndPhoneNumbers
import org.linphone.core.tools.Log
import org.linphone.databinding.ChatListFragmentBinding
import org.linphone.ui.fileviewer.FileViewerActivity
import org.linphone.ui.GenericActivity
import org.linphone.ui.fileviewer.MediaViewerActivity
import org.linphone.ui.main.MainActivity.Companion.ARGUMENTS_CONVERSATION_ID
import org.linphone.ui.main.chat.adapter.ConversationsListAdapter
import org.linphone.ui.main.chat.model.ConversationModel
import org.linphone.ui.main.chat.viewmodel.ConversationsListViewModel
import org.linphone.ui.main.contacts.model.ContactNumberOrAddressClickListener
import org.linphone.ui.main.contacts.model.ContactNumberOrAddressModel
import org.linphone.ui.main.contacts.model.NumberOrAddressPickerDialogModel
import org.linphone.ui.main.fragment.AbstractMainFragment
import org.linphone.utils.ConfirmationDialogModel
import org.linphone.utils.DialogUtils
import org.linphone.utils.Event
import org.linphone.utils.LinphoneUtils
import org.linphone.utils.RecyclerViewHeaderDecoration
import org.solplatform.solsip.promo.ui.PromoBannerView
import org.linphone.ui.main.promo.ui.AdBannerDialog
import org.linphone.ui.main.promo.viewmodel.PromoViewModel

@UiThread
class ConversationsListFragment : AbstractMainFragment() {
    companion object {
        private const val TAG = "[Conversations List Fragment]"
    }

    /** Получить ConversationsListViewModel для вызова filter() из других фрагментов */
    fun getChatListViewModel(): ConversationsListViewModel = listViewModel

    private lateinit var binding: ChatListFragmentBinding

    private lateinit var listViewModel: ConversationsListViewModel

    private lateinit var adapter: ConversationsListAdapter

    private var bottomSheetDialog: BottomSheetDialogFragment? = null

    private val numberOrAddressClickListener = object : ContactNumberOrAddressClickListener {
        @UiThread
        override fun onClicked(model: ContactNumberOrAddressModel) {
            coreContext.postOnCoreThread {
                val address = model.address
                if (address != null) {
                    Log.i("$TAG Creating 1-1 conversation with to [${address.asStringUriOnly()}]")
                    listViewModel.createOneToOneChatRoomWith(address)
                }
            }
        }

        override fun onLongPress(model: ContactNumberOrAddressModel) { }
    }

    private val dataObserver = object : RecyclerView.AdapterDataObserver() {
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            Log.i("$TAG [$itemCount] added, scrolling to top")
            binding.conversationsList.scrollToPosition(0)
        }

        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
            Log.i("$TAG [$itemCount] moved, scrolling to top")
            binding.conversationsList.scrollToPosition(0)
        }

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) { }
    }

    override fun onDefaultAccountChanged() {
        Log.i(
            "$TAG Default account changed, updating avatar in top bar & re-computing conversations"
        )
        listViewModel.filter()
    }

    override fun onCreateAnimation(transit: Int, enter: Boolean, nextAnim: Int): Animation? {
        if (
            findNavController().currentDestination?.id == R.id.startConversationFragment ||
            findNavController().currentDestination?.id == R.id.meetingWaitingRoomFragment
        ) {
            // Holds fragment in place while new fragment slides over it
            return AnimationUtils.loadAnimation(activity, R.anim.hold)
        }
        return super.onCreateAnimation(transit, enter, nextAnim)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        adapter = ConversationsListAdapter()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = ChatListFragmentBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Load promo banner — если реклама скрыта, не вызываем loadPromo()
        val prefs = requireContext().getSharedPreferences("promo_prefs", 0)
        val hideUntil = prefs.getLong("ad_hide_until", 0L)
        if (System.currentTimeMillis() >= hideUntil) {
            binding.promoBanner?.let { PromoBannerView.loadPromo(it) }
        }

        listViewModel = ViewModelProvider(this)[ConversationsListViewModel::class.java]

        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = listViewModel
        observeToastEvents(listViewModel)

        binding.conversationsList.setHasFixedSize(true)
        binding.conversationsList.layoutManager = LinearLayoutManager(requireContext())
        binding.conversationsList.outlineProvider = outlineProvider

        val headerItemDecoration = RecyclerViewHeaderDecoration(requireContext(), adapter)
        binding.conversationsList.addItemDecoration(headerItemDecoration)

        adapter.conversationLongClickedEvent.observe(viewLifecycleOwner) {
            it.consume { model ->
                val modalBottomSheet = ConversationDialogFragment(
                    model.isMuted.value == true,
                    model.isGroup,
                    model.isReadOnly.value == true,
                    (model.unreadMessageCount.value ?: 0) > 0,
                    model.isNotFromContacts,
                    { // onDismiss
                        adapter.resetSelection()
                    },
                    { // onMarkConversationAsRead
                        Log.i("$TAG Marking conversation [${model.id}] as read")
                        model.markAsRead()
                    },
                    { // onToggleMute
                        Log.i("$TAG Changing mute status of conversation [${model.id}]")
                        model.toggleMute()
                    },
                    { // onCall
                        Log.i("$TAG Calling conversation [${model.id}]")
                        model.call()
                    },
                    { // onAddToContacts
                        Log.i("$TAG Adding conversation [${model.id}] peer to contacts")
                        addConversationPeerToContacts(model)
                    },
                    { // onRestoreNotifications
                        Log.i("$TAG Restoring notifications for conversation [${model.id}]")
                        restoreConversationNotifications(model)
                    },
                    { // onBlacklist
                        Log.i("$TAG Blacklisting conversation [${model.id}]")
                        blacklistConversation(model)
                    },
                    { // onDeleteConversation
                        showDeleteConfirmationDialog(model)
                    },
                    { // onLeaveGroup
                        showLeaveConfirmationDialog(model)
                    }
                )
                modalBottomSheet.show(parentFragmentManager, ConversationDialogFragment.TAG)
                bottomSheetDialog = modalBottomSheet
            }
        }

        adapter.conversationClickedEvent.observe(viewLifecycleOwner) {
            it.consume { model ->
                Log.i("NAV_FLOW", ">>> [1] conversationClicked: id=${model.id}, chatRoom=${model.chatRoom?.identifier}")
                sharedViewModel.displayedChatRoom = model.chatRoom
                Log.i("NAV_FLOW", ">>> [2] posted showConversationEvent id=${model.id}, displayedChatRoom=${sharedViewModel.displayedChatRoom?.identifier}")
                sharedViewModel.showConversationEvent.value = Event(model.id)
            }
        }

        adapter.createConversationWithFriendClickedEvent.observe(viewLifecycleOwner) {
            it.consume { friend ->
                Log.i("NAV_FLOW", ">>> [1] createConversationWithFriendClicked: friend=${friend.name}")
                coreContext.postOnCoreThread {
                    val singleAvailableAddress = LinphoneUtils.getSingleAvailableAddressForFriend(friend)
                    if (singleAvailableAddress != null) {
                        Log.i("NAV_FLOW", ">>> [2] 1 address for ${friend.name}, calling createOneToOneChatRoomWith")
                        listViewModel.createOneToOneChatRoomWith(singleAvailableAddress)
                    } else {
                        val list = friend.getListOfSipAddressesAndPhoneNumbers(numberOrAddressClickListener)
                        Log.i(
                            "NAV_FLOW",
                            "[${list.size}] addresses for ${friend.name}, showing dialog"
                        )
                        coreContext.postOnMainThread {
                            showNumbersOrAddressesDialog(list)
                        }
                    }
                }
            }
        }

        adapter.createConversationWithAddressClickedEvent.observe(viewLifecycleOwner) {
            it.consume { address ->
                Log.i("$TAG Creating 1-1 conversation with to [${address.asStringUriOnly()}]")
                listViewModel.createOneToOneChatRoomWith(address)
            }
        }

        binding.setOnNewConversationClicked {
            if (findNavController().currentDestination?.id == R.id.conversationsListFragment) {
                Log.i("$TAG Navigating to start conversation fragment")
                val action =
                    ConversationsListFragmentDirections.actionConversationsListFragmentToStartConversationFragment()
                findNavController().navigate(action)
            }
        }
        
        // Кнопка рекламы (эмодзи) — показывает рекламный баннер
        val adEmojiBtn = binding.root.findViewById<androidx.appcompat.widget.AppCompatTextView>(R.id.ad_button)
        adEmojiBtn?.let { btn ->
            val promoViewModel = ViewModelProvider(requireActivity())[PromoViewModel::class.java]
            (promoViewModel as PromoViewModel).setSharedViewModel(sharedViewModel)
            
            // Читаем из prefs сразу (LiveData может быть ещё не загружено)
            val rawEmoji = prefs.getString("emoji_button_text", "") ?: ""
            val savedEmoji = rawEmoji.takeIf { it.isNotEmpty() } ?: "🎞️"
            val savedSize = prefs.getInt("emoji_size_sp", 45)
            val savedMirrored = prefs.getBoolean("emoji_mirrored", false)
            val savedOffset = prefs.getInt("emoji_horizontal_offset", 0)
            val isAdHidden = System.currentTimeMillis() < hideUntil
            
            btn.text = savedEmoji
            btn.textSize = savedSize.toFloat()
            btn.scaleX = if (savedMirrored) -1f else 1f
            val params = btn.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            params.marginStart = savedOffset.dpToPx(requireContext())
            btn.layoutParams = params
            
            btn.visibility = if (isAdHidden) View.GONE else View.VISIBLE
            
            // Наблюдаем за изменениями
            promoViewModel.emojiButtonText.observe(viewLifecycleOwner) { emoji ->
                btn.text = emoji
            }
            
            promoViewModel.emojiSizeSp.observe(viewLifecycleOwner) { size ->
                btn.textSize = size.toFloat()
            }
            
            promoViewModel.emojiMirrored.observe(viewLifecycleOwner) { mirrored ->
                btn.scaleX = if (mirrored) -1f else 1f
            }
            
            promoViewModel.emojiHorizontalOffset.observe(viewLifecycleOwner) { offset ->
                val newParams = btn.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
                newParams.marginStart = offset.dpToPx(requireContext())
                btn.layoutParams = newParams
            }
            
            btn.setOnClickListener {
                val now = System.currentTimeMillis()
                if (now < hideUntil) {
                    Log.i(TAG, "AdBannerDialog: ad is hidden until $hideUntil")
                    return@setOnClickListener
                }
                
                val isNight = try {
                    val mode = requireContext().resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
                    mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
                } catch (e: Exception) {
                    false
                }
                val isLandscape = try {
                    val orientation = requireContext().resources.configuration.orientation
                    orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                } catch (e: Exception) {
                    false
                }
                
                val imageUrl = PromoBannerView.getImageUrlForTheme(requireContext())
                val externalUrl = prefs.getString("external_url", "") ?: ""
                val fontSize = prefs.getInt("font_size", 14)
                
                Log.i(TAG, "AdBannerDialog: showing ad (night=$isNight, landscape=$isLandscape, url=$imageUrl)")
                
                AdBannerDialog.show(childFragmentManager, externalUrl, fontSize)
            }
        }

        listViewModel.conversations.observe(viewLifecycleOwner) {
            adapter.submitList(it)

            // Wait for adapter to have items before setting it in the RecyclerView,
            // otherwise scroll position isn't retained
            if (binding.conversationsList.adapter != adapter) {
                binding.conversationsList.adapter = adapter
            }

            Log.i("$TAG Conversations list ready with [${it.size}] items")
            listViewModel.fetchInProgress.value = false
        }

        listViewModel.chatRoomCreatedEvent.observe(viewLifecycleOwner) {
            it.consume { conversationId ->
                Log.i("$TAG Conversation [$conversationId] has been created, navigating to it")
                val action = ConversationFragmentDirections.actionGlobalConversationFragment(conversationId)
                binding.chatNavContainer.findNavController().navigate(action)
            }
        }

        sharedViewModel.showConversationEvent.observe(viewLifecycleOwner) { event ->
            event.consume { conversationId ->
                Log.i("NAV_FLOW", ">>> [B] showConversationEvent OBSERVED id=$conversationId, isResumed=$isResumed")

                try {
                    val action = ConversationFragmentDirections
                        .actionGlobalConversationFragment(conversationId)

                    binding.chatNavContainer.findNavController().navigate(action)
                    Log.i("NAV_FLOW", ">>> [C] Navigation done")
                } catch (e: Exception) {
                    Log.e("NAV_FLOW", ">>> [D] Failed to navigate: ${e.message}", e)
                }
            }
        }

        sharedViewModel.goToMeetingWaitingRoomEvent.observe(viewLifecycleOwner) {
            it.consume { uri ->
                if (findNavController().currentDestination?.id == R.id.conversationsListFragment) {
                    Log.i("$TAG Navigating to meeting waiting room fragment with URI [$uri]")
                    val action =
                        ConversationsListFragmentDirections.actionConversationsListFragmentToMeetingWaitingRoomFragment(
                            uri
                        )
                    findNavController().navigate(action)
                } else {
                    Log.e("$TAG Failed to navigate to meeting waiting room, wrong current destination (expected conversationsListFragment but was something else)")
                }
            }
        }

        sharedViewModel.goToAccountProfileEvent.observe(viewLifecycleOwner) {
            it.consume {
                if (findNavController().currentDestination?.id == R.id.conversationsListFragment) {
                    val identity = LinphoneUtils.getDefaultAccount()?.params?.identityAddress?.asStringUriOnly().orEmpty()
                    val action =
                        ConversationsListFragmentDirections.actionConversationsListFragmentToAccountProfileFragment(
                            identity
                        )
                    findNavController().navigate(action)
                }
            }
        }

        sharedViewModel.displayFileEvent.observe(viewLifecycleOwner) {
            it.consume { bundle ->
                if (findNavController().currentDestination?.id == R.id.conversationsListFragment) {
                    val path = bundle.getString("path", "")
                    val isMedia = bundle.getBoolean("isMedia", false)
                    if (path.isEmpty()) {
                        Log.e("$TAG Can't navigate to file viewer for empty path!")
                        return@consume
                    }

                    Log.i(
                        "$TAG Navigating to [${if (isMedia) "media" else "file"}] viewer fragment with path [$path]"
                    )
                    if (isMedia) {
                        val intent = Intent(requireActivity(), MediaViewerActivity::class.java)
                        intent.putExtras(bundle)
                        startActivity(intent)
                    } else {
                        val intent = Intent(requireActivity(), FileViewerActivity::class.java)
                        intent.putExtras(bundle)
                        startActivity(intent)
                    }
                }
            }
        }

        sharedViewModel.updateConversationLastMessageEvent.observe(viewLifecycleOwner) {
            it.consume { conversationId ->
                val model = listViewModel.conversations.value.orEmpty().find { wrapperModel ->
                    wrapperModel.conversationModel?.id == conversationId
                }
                model?.conversationModel?.updateLastMessageInfo()
            }
        }

        sharedViewModel.forceRefreshDisplayedConversationEvent.observe(viewLifecycleOwner) {
            it.consume {
                val displayChatRoom = sharedViewModel.displayedChatRoom
                if (displayChatRoom != null) {
                    val found = listViewModel.conversations.value.orEmpty().find { wrapperModel ->
                        wrapperModel.conversationModel?.chatRoom == displayChatRoom
                    }
                    found?.conversationModel?.updateMuteState()
                }
            }
        }

        sharedViewModel.updateUnreadMessageCountForCurrentConversationEvent.observe(
            viewLifecycleOwner
        ) {
            it.consume {
                val displayChatRoom = sharedViewModel.displayedChatRoom
                if (displayChatRoom != null) {
                    val found = listViewModel.conversations.value.orEmpty().find { model ->
                        model.conversationModel?.chatRoom == displayChatRoom
                    }
                    found?.conversationModel?.updateUnreadCount()
                }
                listViewModel.updateUnreadMessagesCount()
            }
        }

        // AbstractMainFragment related

        listViewModel.title.value = getString(R.string.bottom_navigation_conversations_label)
        setViewModel(listViewModel)
        initViews(
            binding.slidingPaneLayout,
            binding.topBar,
            binding.bottomNavBar,
            R.id.conversationsListFragment
        )

        // Handle intent params if any

        val args = arguments
        if (args != null) {
            val conversationId = args.getString(ARGUMENTS_CONVERSATION_ID)
            if (!conversationId.isNullOrEmpty()) {
                Log.i("$TAG Found conversation ID [$conversationId] in arguments")
                sharedViewModel.showConversationEvent.value = Event(conversationId)
                args.clear()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Log.i("NAV_FLOW", ">>> [A] ConversationsListFragment RESUMED, currentDestination=${(activity as? androidx.navigation.fragment.NavHostFragment)?.navController?.currentDestination?.id}")

        // Если StartConversationFragment передал displayedChatRoom — открываем чат
        val pendingChatRoom = sharedViewModel.displayedChatRoom
        if (pendingChatRoom != null) {
            Log.i("NAV_FLOW", ">>> [A.1] Opening chat from displayedChatRoom: ${pendingChatRoom.identifier}")
            val conversationId = pendingChatRoom.identifier
            if (!conversationId.isNullOrEmpty()) {
                try {
                    val args = Bundle().apply {
                        putString("conversationId", conversationId)
                        // Передаём pendingPromoJson через Bundle
                        sharedViewModel.pendingPromoJson?.let { json ->
                            Log.i("NAV_FLOW", ">>> [A.1.1] Passing pendingPromoJson to conversationFragment (len=${json.length})")
                            putString("pendingPromoJson", json)
                        }
                    }
                    binding.chatNavContainer.findNavController().navigate(R.id.conversationFragment, args)
                    Log.i("NAV_FLOW", ">>> [A.2] Chat opened from displayedChatRoom")

                    // Теперь можно очистить — чат открыт
                    sharedViewModel.displayedChatRoom = null
                    sharedViewModel.pendingPromoJson = null
                } catch (e: Exception) {
                    Log.e("NAV_FLOW", ">>> [A.3] Failed to open chat: ${e.message}", e)
                }
            }
        }

        // Reload promo banner when returning to this tab
        Log.i(TAG, "onResume: reloading promo banner")
        val prefs = requireContext().getSharedPreferences("promo_prefs", 0)
        val hideUntil = prefs.getLong("ad_hide_until", 0L)
        if (System.currentTimeMillis() >= hideUntil) {
            binding.promoBanner?.let { PromoBannerView.loadPromo(it) }
        }
        
        // Обновляем кнопку эмодзи из prefs
        updateEmojiButtonFromPrefs()

        if (listViewModel.hideConversations.value == true) {
            Log.w(
                "$TAG Resuming fragment that should no longer be accessible, going to contacts list instead"
            )
            sharedViewModel.navigateToContactsEvent.value = Event(true)
        }

        try {
            adapter.registerAdapterDataObserver(dataObserver)
        } catch (e: IllegalStateException) {
            Log.e("$TAG Failed to unregister data observer to adapter: $e")
        }

        if (shouldRefreshDataInOnResume()) {
            Log.i("$TAG Keep app alive setting is enabled, refreshing view just in case")
            listViewModel.filter()
        }
    }

    override fun onPause() {
        super.onPause()

        bottomSheetDialog?.dismiss()
        bottomSheetDialog = null

        try {
            adapter.unregisterAdapterDataObserver(dataObserver)
        } catch (e: IllegalStateException) {
            Log.e("$TAG Failed to unregister data observer to adapter: $e")
        }
    }

    private fun showNumbersOrAddressesDialog(list: List<ContactNumberOrAddressModel>) {
        val numberOrAddressModel = NumberOrAddressPickerDialogModel(list)
        val dialog =
            DialogUtils.getNumberOrAddressPickerDialog(
                requireActivity(),
                numberOrAddressModel
            )

        numberOrAddressModel.dismissEvent.observe(viewLifecycleOwner) { event ->
            event.consume {
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun updateEmojiButtonFromPrefs() {
        val adEmojiBtn = binding.root.findViewById<androidx.appcompat.widget.AppCompatTextView>(R.id.ad_button)
        if (adEmojiBtn == null) return
        
        val prefs = requireContext().getSharedPreferences("promo_prefs", 0)
        val rawEmoji = prefs.getString("emoji_button_text", "") ?: ""
        val emoji = rawEmoji.takeIf { it.isNotEmpty() } ?: "🎞️"
        val size = prefs.getInt("emoji_size_sp", 45)
        val mirrored = prefs.getBoolean("emoji_mirrored", false)
        val offset = prefs.getInt("emoji_horizontal_offset", 0)
        val hideUntil = prefs.getLong("ad_hide_until", 0L)
        val isAdHidden = System.currentTimeMillis() < hideUntil
        
        adEmojiBtn.text = emoji
        adEmojiBtn.textSize = size.toFloat()
        adEmojiBtn.scaleX = if (mirrored) -1f else 1f
        val params = adEmojiBtn.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        params.marginStart = offset.dpToPx(requireContext())
        adEmojiBtn.layoutParams = params
        
        adEmojiBtn.visibility = if (isAdHidden) View.GONE else View.VISIBLE
    }

    private fun Int.dpToPx(context: android.content.Context): Int {
        return (this * context.resources.displayMetrics.density).toInt()
    }

    @UiThread
    private fun addConversationPeerToContacts(model: ConversationModel) {
        if (corePreferences.disableAddContact) {
            (requireActivity() as GenericActivity).showRedToast(
                getString(R.string.admin_contacts_add_disabled),
                R.drawable.warning_circle
            )
            return
        }

        coreContext.postOnCoreThread {
            val peer =
                org.linphone.antispam.UnknownConversationClassifier.remotePeerForAction(model.chatRoom)
            coreContext.postOnMainThread {
                if (peer == null) {
                    (requireActivity() as GenericActivity).showRedToast(
                        getString(R.string.conversation_info_no_address_to_add_to_contact_toast),
                        R.drawable.warning_circle
                    )
                } else {
                    sharedViewModel.sipAddressToAddToNewContact = peer.asStringUriOnly()
                    sharedViewModel.navigateToContactsEvent.value = Event(true)
                    sharedViewModel.showNewContactEvent.value = Event(true)
                }
            }
        }
    }

    @UiThread
    private fun restoreConversationNotifications(model: ConversationModel) {
        coreContext.postOnCoreThread {
            val peer =
                org.linphone.antispam.UnknownConversationClassifier.remotePeerForAction(model.chatRoom)
                ?: return@postOnCoreThread
            org.linphone.antispam.UnknownSenderStore(coreContext.context)
                .markNotificationAllowed(peer.asStringUriOnly())

            coreContext.postOnMainThread {
                listViewModel.filter()
                (requireActivity() as GenericActivity).showGreenToast(
                    getString(R.string.conversation_notifications_restored_toast),
                    R.drawable.check
                )
            }
        }
    }

    @UiThread
    private fun blacklistConversation(model: ConversationModel) {
        coreContext.postOnCoreThread {
            val peer =
                org.linphone.antispam.UnknownConversationClassifier.remotePeerForAction(model.chatRoom)
                ?: return@postOnCoreThread
            org.linphone.antispam.SpamSettingsStore(coreContext.context)
                .addToBlacklist(peer.asStringUriOnly())

            // Remove the spam conversation right away, silently.
            val chatRoom = model.chatRoom
            org.linphone.antispam.UnknownMessagesAutoDelete.markChatRoomDeletedSilently(
                chatRoom.identifier.orEmpty()
            )
            chatRoom.core.deleteChatRoom(chatRoom)

            coreContext.postOnMainThread {
                listViewModel.filter()
                (requireActivity() as GenericActivity).showGreenToast(
                    getString(R.string.conversation_blacklisted_toast),
                    R.drawable.check
                )
            }
        }
    }

    private fun showDeleteConfirmationDialog(conversationModel: ConversationModel) {
        val dialogModel = ConfirmationDialogModel()
        val dialog = DialogUtils.getDeleteConversationConfirmationDialog(
            requireActivity(),
            dialogModel
        )

        dialogModel.dismissEvent.observe(viewLifecycleOwner) {
            it.consume {
                dialog.dismiss()
            }
        }

        dialogModel.confirmEvent.observe(viewLifecycleOwner) {
            it.consume {
                Log.i("$TAG Deleting conversation [${conversationModel.id}]")
                conversationModel.delete()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun showLeaveConfirmationDialog(conversationModel: ConversationModel) {
        val dialogModel = ConfirmationDialogModel()
        val dialog = DialogUtils.getLeaveConversationConfirmationDialog(
            requireActivity(),
            dialogModel
        )

        dialogModel.dismissEvent.observe(viewLifecycleOwner) {
            it.consume {
                dialog.dismiss()
            }
        }

        dialogModel.confirmEvent.observe(viewLifecycleOwner) {
            it.consume {

                Log.i("$TAG Leaving group conversation [${conversationModel.id}]")
                conversationModel.leaveGroup()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    /** Returns the NavController for the chat_nav_graph (used by StartConversationFragment). */
    fun getChatNavController(): androidx.navigation.NavController? {
        val parent = requireActivity().supportFragmentManager
            .findFragmentById(R.id.conversationsListFragment) as? ConversationsListFragment
        val navHost = parent?.childFragmentManager
            ?.findFragmentById(R.id.chat_nav_container) as? NavHostFragment
        return navHost?.let { NavHostFragment.findNavController(it) }
    }
}
