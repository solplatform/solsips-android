package org.linphone.ui.main.admin.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.UiThread
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.linphone.R
import org.linphone.databinding.AdminAccountListCellBinding
import org.linphone.ui.main.admin.model.AdminAccountModel

class AdminAccountsAdapter(
    private val onOpen: (AdminAccountModel) -> Unit,
    private val onContact: (AdminAccountModel) -> Unit,
    private val onEdit: (AdminAccountModel) -> Unit,
    private val onDelete: (AdminAccountModel) -> Unit,
    private val onShare: (AdminAccountModel) -> Unit
) : ListAdapter<AdminAccountModel, AdminAccountsAdapter.ViewHolder>(DiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding: AdminAccountListCellBinding = DataBindingUtil.inflate(
            LayoutInflater.from(parent.context),
            R.layout.admin_account_list_cell,
            parent,
            false
        )
        binding.lifecycleOwner = parent.findViewTreeLifecycleOwner()
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        val binding: AdminAccountListCellBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        @UiThread
        fun bind(model: AdminAccountModel) {
            with(binding) {
                this.model = model
                openClickListener = android.view.View.OnClickListener { onOpen(model) }
                contactClickListener = android.view.View.OnClickListener { onContact(model) }
                editClickListener = android.view.View.OnClickListener { onEdit(model) }
                deleteClickListener = android.view.View.OnClickListener { onDelete(model) }
                shareClickListener = android.view.View.OnClickListener { onShare(model) }
                executePendingBindings()
            }
        }
    }

    private class DiffCallback : DiffUtil.ItemCallback<AdminAccountModel>() {
        override fun areItemsTheSame(oldItem: AdminAccountModel, newItem: AdminAccountModel): Boolean {
            return oldItem.account.id == newItem.account.id
        }

        override fun areContentsTheSame(oldItem: AdminAccountModel, newItem: AdminAccountModel): Boolean {
            return oldItem == newItem
        }
    }
}
