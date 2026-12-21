package org.linphone.ui.main.admin.viewmodel

import androidx.annotation.UiThread
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.R
import org.linphone.core.admin.AdminApiClient
import org.linphone.core.admin.AdminEndpointResolver
import org.linphone.core.admin.AdminSessionCredentials
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.tools.Log
import org.linphone.ui.GenericViewModel
import org.linphone.ui.main.admin.model.AdminAccountModel
import org.linphone.utils.Event

class AdminViewModel
    @UiThread
    constructor() : GenericViewModel() {
    companion object {
        private const val TAG = "[Admin ViewModel]"

        /** used / limit / left (own) / free after allocations / allocated to child admins */
        fun formatQuotaLabel(
            ctx: android.content.Context,
            used: Int,
            limit: Int?,
            allocated: Int = 0
        ): String {
            return if (limit == null) {
                if (allocated > 0) {
                    ctx.getString(R.string.admin_quota_unlimited_allocated_fmt, used, allocated)
                } else {
                    ctx.getString(R.string.admin_quota_unlimited_fmt, used)
                }
            } else {
                val left = (limit - used).coerceAtLeast(0)
                val free = (limit - used - allocated).coerceAtLeast(0)
                ctx.getString(R.string.admin_quota_fmt, used, limit, left, free, allocated)
            }
        }
    }

    val titleIdentity = MutableLiveData<String>()
    val myQuotaText = MutableLiveData("")
    val showAdminUi = MutableLiveData(false)
    val canCreateAdmins = MutableLiveData(false)
    val canGrantAdminCreate = MutableLiveData(false)
    /** Actor may set child admin quota to unlimited (only if own quota is unlimited). */
    val canGrantUnlimitedQuota = MutableLiveData(false)
    val accounts = MutableLiveData<List<AdminAccountModel>>(emptyList())
    val emptyLevel = MutableLiveData(false)
    val parentPathText = MutableLiveData<String>()
    val canGoUp = MutableLiveData(false)
    val busy = MutableLiveData(false)

    val closeEvent: MutableLiveData<Event<Boolean>> by lazy { MutableLiveData() }

    private var endpoint: AdminApiClient.Endpoint? = null
    private var token: String = ""
    private var me: AdminApiClient.Me? = null
    private var currentParentId: Long = 0
    private val parentStack = ArrayDeque<Long>()

    /** Credentials known only during this session (account created or password changed here). */
    fun shareCredentialsFor(identity: String): AdminSessionCredentials.Credentials? {
        return AdminSessionCredentials.forIdentity(identity)
    }

    private fun rememberPassword(login: String, password: String, domain: String) {
        AdminSessionCredentials.remember(login, password, domain)
    }

    private fun ctx() = coreContext.context

    private fun requireEndpoint(): AdminApiClient.Endpoint? = endpoint?.takeIf { it.baseUrl.isNotBlank() }

    @UiThread
    fun start() {
        busy.value = true
        parentStack.clear()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { authenticateAndLoad() }
            busy.value = false
            when (outcome) {
                is LoadOk -> {
                    showAdminUi.value = true
                    titleIdentity.value = outcome.me.identity
                    canCreateAdmins.value = outcome.me.canCreateAdmins
                    canGrantAdminCreate.value = outcome.me.canGrantAdminCreate
                    applyMeQuota(
                        outcome.me.subscriberCount,
                        outcome.me.subscriberQuota,
                        outcome.me.allocatedSubscriberQuota
                    )
                    applyChildren(outcome.parentId, outcome.list)
                }
                is LoadErr -> {
                    showAdminUi.value = false
                    showFormattedRedToast(outcome.message, R.drawable.warning_circle)
                    Log.w("$TAG ${outcome.message}")
                }
            }
        }
    }

    @UiThread
    fun refresh() {
        if (token.isBlank() || requireEndpoint() == null) {
            start()
            return
        }
        busy.value = true
        viewModelScope.launch {
            val ep = requireEndpoint()!!
            val meResult = withContext(Dispatchers.IO) {
                AdminApiClient.me(ep, token)
            }
            when (meResult) {
                is AdminApiClient.Result.Ok -> {
                    me = meResult.value
                    applyMeQuota(
                        meResult.value.subscriberCount,
                        meResult.value.subscriberQuota,
                        meResult.value.allocatedSubscriberQuota
                    )
                }
                is AdminApiClient.Result.Err -> {
                    busy.value = false
                    toastErr(meResult)
                    return@launch
                }
            }
            val r = withContext(Dispatchers.IO) {
                AdminApiClient.listChildren(ep, token, currentParentId)
            }
            busy.value = false
            when (r) {
                is AdminApiClient.Result.Ok -> {
                    val page = r.value
                    if (me != null && page.parentId == me!!.id) {
                        me = me!!.copy(
                            subscriberCount = page.parentSubscriberCount,
                            allocatedSubscriberQuota = page.parentAllocatedSubscriberQuota
                        )
                        applyMeQuota(
                            page.parentSubscriberCount,
                            me!!.subscriberQuota,
                            page.parentAllocatedSubscriberQuota
                        )
                    }
                    applyChildren(page.parentId, page.accounts)
                }
                is AdminApiClient.Result.Err -> toastErr(r)
            }
        }
    }

    @UiThread
    fun goUp() {
        if (parentStack.isEmpty()) return
        val parent = parentStack.removeLast()
        loadChildren(parent)
    }

    @UiThread
    fun openChild(account: AdminApiClient.BranchAccount) {
        if (account.role != "admin") {
            showRedToast(R.string.admin_no_children, R.drawable.warning_circle)
            return
        }
        parentStack.addLast(currentParentId)
        loadChildren(account.id)
    }

    @UiThread
    fun deleteAccount(account: AdminApiClient.BranchAccount) {
        val ep = requireEndpoint() ?: return
        busy.value = true
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                if (account.role == "admin") {
                    AdminApiClient.deleteAdmin(ep, token, account.id)
                } else {
                    AdminApiClient.deleteSubscriber(ep, token, account.id)
                }
            }
            busy.value = false
            when (r) {
                is AdminApiClient.Result.Ok -> {
                    showFormattedGreenToast(
                        ctx().getString(R.string.admin_deleted_fmt, account.identity),
                        R.drawable.trash_simple
                    )
                    refresh()
                }
                is AdminApiClient.Result.Err -> toastErr(r)
            }
        }
    }

    @UiThread
    fun saveAccountEdit(
        account: AdminApiClient.BranchAccount,
        newPassword: String?,
        activated: Boolean,
        canCreateAdmins: Boolean? = null,
        canGrantAdminCreate: Boolean? = null,
        subscriberQuota: Int? = null,
        clearQuota: Boolean = false,
        comment: String? = null
    ) {
        val ep = requireEndpoint() ?: return
        val actorUnlimited = me?.subscriberQuota == null
        if (clearQuota && !actorUnlimited) {
            showRedToast(R.string.admin_err_unlimited_quota_forbidden, R.drawable.warning_circle)
            return
        }
        busy.value = true
        viewModelScope.launch {
            val password = newPassword?.trim()?.takeIf { it.isNotEmpty() }
            val grantOk = me?.canGrantAdminCreate == true
            val note = comment?.trim().orEmpty()
            val r = withContext(Dispatchers.IO) {
                if (account.role == "admin") {
                    val create = if (grantOk) canCreateAdmins else null
                    var grant = if (grantOk) canGrantAdminCreate else null
                    if (grant == true && create != true) {
                        grant = false
                    }
                    AdminApiClient.patchAdmin(
                        ep,
                        token,
                        account.id,
                        activated = activated,
                        password = password,
                        canCreateAdmins = create,
                        canGrantAdminCreate = grant,
                        subscriberQuota = subscriberQuota,
                        clearQuota = clearQuota,
                        comment = note
                    )
                } else {
                    AdminApiClient.patchSubscriber(
                        ep,
                        token,
                        account.id,
                        activated = activated,
                        password = password,
                        comment = note
                    )
                }
            }
            busy.value = false
            when (r) {
                is AdminApiClient.Result.Ok -> {
                    showFormattedGreenToast(
                        ctx().getString(R.string.admin_updated_fmt, r.value.identity),
                        R.drawable.check
                    )
                    if (password != null) {
                        rememberPassword(account.login, password, account.domain)
                    }
                    refresh()
                }
                is AdminApiClient.Result.Err -> toastErr(r)
            }
        }
    }

    @UiThread
    fun createSubscriber(login: String, password: String, comment: String = "") {
        if (login.isBlank() || password.isBlank()) {
            showRedToast(R.string.admin_login_password_required, R.drawable.warning_circle)
            return
        }
        val ep = requireEndpoint() ?: return
        busy.value = true
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                AdminApiClient.createSubscriber(
                    ep,
                    token,
                    login.trim(),
                    password,
                    ownerId = currentParentId,
                    comment = comment.trim().takeIf { it.isNotEmpty() }
                )
            }
            busy.value = false
            when (r) {
                is AdminApiClient.Result.Ok -> {
                    showFormattedGreenToast(
                        ctx().getString(R.string.admin_created_fmt, r.value.identity),
                        R.drawable.check
                    )
                    rememberPassword(login, password, me?.domain.orEmpty())
                    refresh()
                }
                is AdminApiClient.Result.Err -> toastErr(r)
            }
        }
    }

    @UiThread
    fun createAdmin(
        login: String,
        password: String,
        canCreateAdmins: Boolean,
        canGrantAdminCreate: Boolean,
        subscriberQuota: Int?,
        comment: String = ""
    ) {
        if (login.isBlank() || password.isBlank()) {
            showRedToast(R.string.admin_login_password_required, R.drawable.warning_circle)
            return
        }
        val actorUnlimited = me?.subscriberQuota == null
        if (subscriberQuota == null && !actorUnlimited) {
            showRedToast(R.string.admin_quota_required, R.drawable.warning_circle)
            return
        }
        val ep = requireEndpoint() ?: return
        val actorCanGrant = me?.canGrantAdminCreate == true
        val create = canCreateAdmins && actorCanGrant
        val grant = canGrantAdminCreate && actorCanGrant && create
        busy.value = true
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                AdminApiClient.createAdmin(
                    ep,
                    token,
                    login.trim(),
                    password,
                    canCreateAdmins = create,
                    canGrantAdminCreate = grant,
                    subscriberQuota = subscriberQuota,
                    ownerId = currentParentId,
                    comment = comment.trim().takeIf { it.isNotEmpty() }
                )
            }
            busy.value = false
            when (r) {
                is AdminApiClient.Result.Ok -> {
                    showFormattedGreenToast(
                        ctx().getString(R.string.admin_admin_created_fmt, r.value.identity),
                        R.drawable.check
                    )
                    rememberPassword(login, password, me?.domain.orEmpty())
                    refresh()
                }
                is AdminApiClient.Result.Err -> toastErr(r)
            }
        }
    }

    private fun loadChildren(parentId: Long) {
        val ep = requireEndpoint() ?: return
        busy.value = true
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                AdminApiClient.listChildren(ep, token, parentId)
            }
            busy.value = false
            when (r) {
                is AdminApiClient.Result.Ok -> {
                    val page = r.value
                    if (me != null && page.parentId == me!!.id) {
                        me = me!!.copy(
                            subscriberCount = page.parentSubscriberCount,
                            allocatedSubscriberQuota = page.parentAllocatedSubscriberQuota
                        )
                        applyMeQuota(
                            page.parentSubscriberCount,
                            me!!.subscriberQuota,
                            page.parentAllocatedSubscriberQuota
                        )
                    }
                    applyChildren(page.parentId, page.accounts)
                }
                is AdminApiClient.Result.Err -> toastErr(r)
            }
        }
    }

    private fun applyMeQuota(used: Int, limit: Int?, allocated: Int = 0) {
        myQuotaText.value = formatQuota(used, limit, allocated)
        canGrantUnlimitedQuota.value = limit == null
    }

    private fun applyChildren(parentId: Long, list: List<AdminApiClient.BranchAccount>) {
        currentParentId = parentId
        canGoUp.value = parentStack.isNotEmpty()
        parentPathText.value = if (parentStack.isEmpty()) {
            ctx().getString(R.string.admin_tree_root)
        } else {
            ctx().getString(R.string.admin_tree_parent_fmt, parentId.toString())
        }
        emptyLevel.value = list.isEmpty()
        bindModelsWithContacts(list)
    }

    /** Re-resolve address-book names for the current level (e.g. after returning from contacts). */
    @UiThread
    fun refreshContactNames() {
        val list = accounts.value?.map { it.account } ?: return
        if (list.isEmpty()) return
        bindModelsWithContacts(list)
    }

    private fun bindModelsWithContacts(list: List<AdminApiClient.BranchAccount>) {
        coreContext.postOnCoreThread {
            val models = list.map { acc ->
                val identity = acc.identity.ifBlank { "${acc.login}@${acc.domain}" }
                val sip = if (identity.startsWith("sip:", ignoreCase = true)) identity else "sip:$identity"
                val address = org.linphone.core.Factory.instance().createAddress(sip)
                val friend = address?.let { coreContext.contactsManager.findContactByAddress(it) }
                AdminAccountModel.from(
                    ctx(),
                    acc,
                    contactName = friend?.name,
                    friendRefKey = friend?.refKey
                )
            }
            coreContext.postOnMainThread {
                accounts.value = models
            }
        }
    }

    private sealed class LoadOutcome

    private data class LoadOk(
        val me: AdminApiClient.Me,
        val parentId: Long,
        val list: List<AdminApiClient.BranchAccount>
    ) : LoadOutcome()

    private data class LoadErr(val message: String) : LoadOutcome()

    private fun authenticateAndLoad(): LoadOutcome {
        val account = coreContext.core.defaultAccount
            ?: return LoadErr(ctx().getString(R.string.admin_no_sip_account))
        val identity = account.params.identityAddress
            ?: return LoadErr(ctx().getString(R.string.admin_no_identity))
        val domain = identity.domain.orEmpty()
        val login = identity.username.orEmpty()
        if (domain.isBlank() || login.isBlank()) {
            return LoadErr(ctx().getString(R.string.admin_empty_login_domain))
        }
        // URL по умолчанию https://{domain}:8092; каталог — только dial IP (для наших доменов).
        val ep = AdminEndpointResolver.forAccount(
            domain,
            DomainCatalogController.loadEntry(domain)
        )
        val password = account.findAuthInfo()?.password.orEmpty()
        if (password.isBlank()) {
            return LoadErr(ctx().getString(R.string.admin_sip_password_missing))
        }
        when (val loginResult = AdminApiClient.login(ep, domain, login, password)) {
            is AdminApiClient.Result.Err -> {
                return if (loginResult.httpCode == 403) {
                    LoadErr(ctx().getString(R.string.admin_not_admin))
                } else {
                    LoadErr(localizeErr(loginResult))
                }
            }
            is AdminApiClient.Result.Ok -> {
                endpoint = ep
                token = loginResult.value.first
                me = loginResult.value.second
                if (me?.role != "admin") {
                    return LoadErr(ctx().getString(R.string.admin_not_admin))
                }
                val rootId = me!!.id
                return when (val children = AdminApiClient.listChildren(ep, token, rootId)) {
                    is AdminApiClient.Result.Err -> LoadErr(localizeErr(children))
                    is AdminApiClient.Result.Ok -> {
                        val page = children.value
                        me = me!!.copy(
                            subscriberCount = page.parentSubscriberCount,
                            allocatedSubscriberQuota = page.parentAllocatedSubscriberQuota
                        )
                        LoadOk(me!!, rootId, page.accounts)
                    }
                }
            }
        }
    }

    private fun toastErr(r: AdminApiClient.Result.Err) {
        showFormattedRedToast(localizeErr(r), R.drawable.warning_circle)
    }

    private fun localizeErr(r: AdminApiClient.Result.Err): String {
        val code = r.code.ifBlank { r.message }
        return when (code) {
            "domain_account_limit" -> {
                val max = r.maxAccounts
                if (r.domain.isNotBlank() && max != null) {
                    val used = r.projected ?: r.current ?: max
                    ctx().getString(R.string.admin_err_domain_account_limit_fmt, r.domain, max, used)
                } else {
                    ctx().getString(R.string.admin_err_domain_account_limit)
                }
            }
            "domain_disabled" -> ctx().getString(R.string.admin_err_domain_disabled)
            "domain_quota_check_failed" -> ctx().getString(R.string.admin_err_domain_quota_check_failed)
            "subscriber quota exceeded" -> ctx().getString(R.string.admin_err_subscriber_quota)
            "unlimited_quota_forbidden" -> ctx().getString(R.string.admin_err_unlimited_quota_forbidden)
            "login already exists" -> ctx().getString(R.string.admin_err_login_exists)
            else -> r.message
        }
    }

    private fun formatQuota(used: Int, limit: Int?, allocated: Int = 0): String =
        formatQuotaLabel(ctx(), used, limit, allocated)
}
