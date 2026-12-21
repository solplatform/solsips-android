package org.linphone.ui.main.admin.model

import android.content.Context
import org.linphone.R
import org.linphone.core.admin.AdminApiClient
import org.linphone.ui.main.admin.viewmodel.AdminViewModel

/** UI row for one account at the current tree level. */
data class AdminAccountModel(
    val account: AdminApiClient.BranchAccount,
    /** Contact display name if found, otherwise SIP identity. */
    val displayName: String,
    /** Always login@domain (or API identity). */
    val identity: String,
    /** sip:login@domain for address book. */
    val sipUri: String,
    val subtitle: String,
    /** Drill into tree (admins only). */
    val canNavigate: Boolean,
    val friendRefKey: String?,
    val contactExists: Boolean
) {
    companion object {
        fun from(
            ctx: Context,
            a: AdminApiClient.BranchAccount,
            contactName: String? = null,
            friendRefKey: String? = null
        ): AdminAccountModel {
            val identity = a.identity.ifBlank { "${a.login}@${a.domain}" }
            val sipUri = if (identity.startsWith("sip:", ignoreCase = true)) {
                identity
            } else {
                "sip:$identity"
            }
            val roleLabel = when (a.role) {
                "admin" -> ctx.getString(R.string.admin_role_admin)
                else -> ctx.getString(R.string.admin_role_subscriber)
            }
            val parts = mutableListOf<String>()
            if (!contactName.isNullOrBlank()) {
                parts.add(identity)
            }
            parts.add(roleLabel)
            if (a.role == "admin") {
                when {
                    a.canGrantAdminCreate -> parts.add(ctx.getString(R.string.admin_cap_super_short))
                    a.canCreateAdmins -> parts.add(ctx.getString(R.string.admin_cap_create_admins_short))
                }
                parts.add(
                    AdminViewModel.formatQuotaLabel(
                        ctx,
                        a.subscriberCount,
                        a.subscriberQuota,
                        a.allocatedSubscriberQuota
                    )
                )
            }
            if (!a.activated) {
                parts.add(ctx.getString(R.string.admin_status_off))
            }
            if (a.childCount > 0) {
                parts.add(ctx.getString(R.string.admin_children_count_fmt, a.childCount))
            }
            if (a.comment.isNotBlank()) {
                parts.add(a.comment.trim())
            }
            return AdminAccountModel(
                account = a,
                displayName = contactName?.takeIf { it.isNotBlank() } ?: identity,
                identity = identity,
                sipUri = sipUri,
                subtitle = parts.joinToString(" · "),
                canNavigate = a.role == "admin",
                friendRefKey = friendRefKey?.takeIf { it.isNotBlank() },
                contactExists = !friendRefKey.isNullOrBlank()
            )
        }
    }
}
