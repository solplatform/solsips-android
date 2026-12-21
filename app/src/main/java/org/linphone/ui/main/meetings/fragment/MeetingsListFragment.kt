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
package org.linphone.ui.main.meetings.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import androidx.annotation.UiThread
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.findNavController
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView.AdapterDataObserver
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import org.linphone.R
import org.linphone.core.tools.Log
import org.linphone.databinding.MeetingsListFragmentBinding
import org.linphone.ui.GenericActivity
import org.linphone.ui.main.fragment.AbstractMainFragment
import org.linphone.utils.ConfirmationDialogModel
import org.linphone.ui.main.meetings.adapter.MeetingsListAdapter
import org.linphone.ui.main.meetings.model.MeetingModel
import org.linphone.ui.main.meetings.viewmodel.MeetingsListViewModel
import org.linphone.utils.AppUtils
import org.linphone.utils.DialogUtils
import org.linphone.utils.Event
import org.linphone.utils.RecyclerViewHeaderDecoration
import org.solplatform.solsip.promo.ui.PromoBannerView
import org.linphone.ui.main.promo.ui.AdBannerDialog
import org.linphone.ui.main.promo.viewmodel.PromoViewModel

@UiThread
class MeetingsListFragment : AbstractMainFragment() {
    companion object {
        private const val TAG = "[Meetings List Fragment]"
    }

    private lateinit var binding: MeetingsListFragmentBinding

    private lateinit var listViewModel: MeetingsListViewModel

    private lateinit var adapter: MeetingsListAdapter

    private var bottomSheetDialog: BottomSheetDialogFragment? = null

    private var meetingViewModelBeingCancelled: MeetingModel? = null

    private val dataObserver = object : AdapterDataObserver() {
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            if (positionStart == 0 && adapter.itemCount == itemCount) {
                // First time we fill the list with messages
                Log.i("$TAG First time meeting list is filled, scrolling to 'today'")
                scrollToToday()
            }
        }
    }

    override fun onDefaultAccountChanged() {
        if (!goToContactsIfMeetingsAreDisabledForCurrentlyDefaultAccount()) {
            Log.i(
                "$TAG Default account changed, updating avatar in top bar & re-computing meetings list"
            )
            listViewModel.filter()
        }
    }

    override fun onCreateAnimation(transit: Int, enter: Boolean, nextAnim: Int): Animation? {
        if (
            findNavController().currentDestination?.id == R.id.scheduleMeetingFragment ||
            findNavController().currentDestination?.id == R.id.meetingWaitingRoomFragment
        ) {
            // Holds fragment in place while new fragment slides over it
            return AnimationUtils.loadAnimation(activity, R.anim.hold)
        }
        return super.onCreateAnimation(transit, enter, nextAnim)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        adapter = MeetingsListAdapter()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = MeetingsListFragmentBinding.inflate(layoutInflater)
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

        listViewModel = ViewModelProvider(this)[MeetingsListViewModel::class.java]

        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = listViewModel

        binding.meetingsList.setHasFixedSize(true)
        val layoutManager = LinearLayoutManager(requireContext())
        binding.meetingsList.layoutManager = layoutManager

        val headerItemDecoration = RecyclerViewHeaderDecoration(requireContext(), adapter)
        binding.meetingsList.addItemDecoration(headerItemDecoration)
        binding.meetingsList.outlineProvider = outlineProvider

        binding.setNewMeetingClicked {
            if (findNavController().currentDestination?.id == R.id.meetingsListFragment) {
                Log.i("$TAG Navigating to schedule meeting fragment")
                val action =
                    MeetingsListFragmentDirections.actionMeetingsListFragmentToScheduleMeetingFragment()
                findNavController().navigate(action)
            }
        }
        
        // Кнопка рекламы (эмодзи) — показывает рекламный баннер
        val adEmojiBtn = binding.root.findViewById<androidx.appcompat.widget.AppCompatTextView>(R.id.ad_button)
        adEmojiBtn?.let { btn ->
            val promoViewModel = ViewModelProvider(requireActivity())[PromoViewModel::class.java]
            (promoViewModel as PromoViewModel).setSharedViewModel(sharedViewModel)
            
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

        binding.setTodayClickListener {
            scrollToToday()
        }

        adapter.meetingClickedEvent.observe(viewLifecycleOwner) {
            it.consume { model ->
                if (model.isCancelled) {
                    Log.w("$TAG Meeting with ID [${model.id}] is cancelled, can't show the details")
                } else {
                    Log.i("$TAG Show meeting with ID [${model.id}]")
                    if (findNavController().currentDestination?.id == R.id.meetingsListFragment) {
                        sharedViewModel.displayedMeeting = model.conferenceInfo
                        val action = MeetingFragmentDirections.actionGlobalMeetingFragment(model.id)
                        binding.meetingsNavContainer.findNavController().navigate(action)
                    }
                }
            }
        }

        listViewModel.meetings.observe(viewLifecycleOwner) {
            val newCount = it.size
            adapter.submitList(it)

            // Wait for adapter to have items before setting it in the RecyclerView,
            // otherwise scroll position isn't retained
            if (binding.meetingsList.adapter != adapter) {
                binding.meetingsList.adapter = adapter
            }

            Log.i("$TAG Meetings list ready with [$newCount] items")
            listViewModel.fetchInProgress.value = false
        }

        listViewModel.cancelMeetingViewModel.conferenceCancelledEvent.observe(viewLifecycleOwner) {
            it.consume {
                Log.i("$TAG Meeting has been cancelled successfully, deleting it")
                (requireActivity() as GenericActivity).showGreenToast(
                    getString(R.string.meeting_info_cancelled_toast),
                    R.drawable.trash_simple
                )

                meetingViewModelBeingCancelled?.delete()
                meetingViewModelBeingCancelled = null
                listViewModel.filter()

                (requireActivity() as GenericActivity).showGreenToast(
                    getString(R.string.meeting_info_deleted_toast),
                    R.drawable.trash_simple
                )
            }
        }

        adapter.meetingLongClickedEvent.observe(viewLifecycleOwner) {
            it.consume { model ->
                val isUserOrganizer = model.isMyselfOrganizer && !model.isCancelled
                val showCancelActionInsteadOfDelete = isUserOrganizer && model.hasNotStartedYet
                val modalBottomSheet = MeetingsMenuDialogFragment(
                    showCancelActionInsteadOfDelete,
                    { // onDismiss
                        adapter.resetSelection()
                    },
                    { // onDelete
                        if (showCancelActionInsteadOfDelete) {
                            Log.i("$TAG Meeting start hasn't started yet and we are the organizer, asking user if it should be cancelled")
                            showCancelMeetingDialog(model)
                        } else {
                            showDeleteMeetingDialog(model)
                        }
                    }
                )
                modalBottomSheet.show(parentFragmentManager, MeetingsMenuDialogFragment.TAG)
                bottomSheetDialog = modalBottomSheet
            }
        }

        sharedViewModel.forceRefreshMeetingsListEvent.observe(viewLifecycleOwner) {
            it.consume {
                Log.i("$TAG We were asked to refresh the meetings list, doing it now")
                listViewModel.filter()
            }
        }

        sharedViewModel.goToMeetingWaitingRoomEvent.observe(viewLifecycleOwner) {
            it.consume { uri ->
                if (findNavController().currentDestination?.id == R.id.meetingsListFragment) {
                    Log.i("$TAG Navigating to meeting waiting room fragment with URI [$uri]")
                    val action =
                        MeetingsListFragmentDirections.actionMeetingsListFragmentToMeetingWaitingRoomFragment(
                            uri
                        )
                    findNavController().navigate(action)
                }
            }
        }

        sharedViewModel.goToScheduleMeetingEvent.observe(viewLifecycleOwner) {
            it.consume { pair ->
                if (findNavController().currentDestination?.id == R.id.meetingsListFragment) {
                    val subject = pair.first
                    val participants = pair.second
                    val participantsArray = participants.toTypedArray()
                    Log.i(
                        "$TAG Going to schedule meeting fragment with pre-populated subject [$subject] and participants array of size [${participantsArray.size}]"
                    )
                    val action =
                        MeetingsListFragmentDirections.actionMeetingsListFragmentToScheduleMeetingFragment(
                            subject,
                            participantsArray
                        )
                    findNavController().navigate(action)
                }
            }
        }

        // AbstractMainFragment related

        listViewModel.title.value = getString(R.string.bottom_navigation_meetings_label)
        setViewModel(listViewModel)
        initViews(
            binding.slidingPaneLayout,
            binding.topBar,
            binding.bottomNavBar,
            R.id.meetingsListFragment
        )
    }

    override fun onPause() {
        super.onPause()

        try {
            adapter.unregisterAdapterDataObserver(dataObserver)
        } catch (e: IllegalStateException) {
            Log.e("$TAG Failed to unregister data observer to adapter: $e")
        }

        bottomSheetDialog?.dismiss()
        bottomSheetDialog = null
    }

    override fun onResume() {
        super.onResume()

        // Reload promo banner when returning to this tab
        Log.i("$TAG", "onResume: reloading promo banner")
        val prefs = requireContext().getSharedPreferences("promo_prefs", 0)
        val hideUntil = prefs.getLong("ad_hide_until", 0L)
        if (System.currentTimeMillis() >= hideUntil) {
            binding.promoBanner?.let { PromoBannerView.loadPromo(it) }
        }
        
        // Обновляем кнопку эмодзи из prefs
        updateEmojiButtonFromPrefs()

        try {
            adapter.registerAdapterDataObserver(dataObserver)
        } catch (e: IllegalStateException) {
            Log.e("$TAG Failed to register data observer to adapter: $e")
        }

        if (shouldRefreshDataInOnResume()) {
            Log.i("$TAG Keep app alive setting is enabled, refreshing view just in case")
            listViewModel.filter()
        }

        goToContactsIfMeetingsAreDisabledForCurrentlyDefaultAccount()
    }

    private fun goToContactsIfMeetingsAreDisabledForCurrentlyDefaultAccount(): Boolean {
        if (listViewModel.hideMeetings.value == true) {
            Log.w(
                "$TAG Resuming fragment that should no longer be accessible, going to contacts list instead"
            )
            sharedViewModel.navigateToContactsEvent.value = Event(true)
            return true
        }
        return false
    }

    private fun scrollToToday() {
        val todayMeeting = listViewModel.meetings.value.orEmpty().find {
            it.isToday
        }
        val index = listViewModel.meetings.value.orEmpty().indexOf(todayMeeting)
        Log.i("$TAG 'Today' is at position [$index]")
        if (index >= 0) {
            binding.meetingsList.smoothScrollToPosition(index) // Workaround to have header decoration visible at top
            (binding.meetingsList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(
                index,
                AppUtils.getDimension(R.dimen.meeting_list_decoration_height).toInt()
            )
        }
    }

    private fun showCancelMeetingDialog(meetingModel: MeetingModel) {
        Log.i("$TAG Meeting is editable, asking whether to cancel it or not before deleting it")

        val model = ConfirmationDialogModel()
        val dialog = DialogUtils.getCancelMeetingDialog(requireContext(), model)

        model.dismissEvent.observe(viewLifecycleOwner) {
            it.consume {
                dialog.dismiss()
            }
        }

        model.confirmEvent.observe(viewLifecycleOwner) {
            it.consume {
                Log.i("$TAG Cancelling meeting [${meetingModel.id}] and sending notification to participants")
                meetingViewModelBeingCancelled = meetingModel
                listViewModel.cancelMeetingViewModel.cancelMeeting(meetingModel.conferenceInfo, true)
                dialog.dismiss()
            }
        }

        model.alternativeChoiceEvent.observe(viewLifecycleOwner) {
            it.consume {
                Log.i("$TAG Cancelling meeting [${meetingModel.id}] without notifying participants")
                meetingViewModelBeingCancelled = meetingModel
                listViewModel.cancelMeetingViewModel.cancelMeeting(meetingModel.conferenceInfo, false)
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun showDeleteMeetingDialog(meetingModel: MeetingModel) {
        val model = ConfirmationDialogModel()
        val dialog = DialogUtils.getDeleteMeetingDialog(requireContext(), model)

        model.dismissEvent.observe(viewLifecycleOwner) {
            it.consume {
                dialog.dismiss()
            }
        }

        model.confirmEvent.observe(viewLifecycleOwner) {
            it.consume {
                Log.i("$TAG Deleting meeting [${meetingModel.id}]")
                meetingModel.delete()
                listViewModel.filter()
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
}
