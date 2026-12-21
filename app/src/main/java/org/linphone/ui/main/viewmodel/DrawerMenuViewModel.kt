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
package org.linphone.ui.main.viewmodel

import androidx.annotation.UiThread
import androidx.annotation.WorkerThread
import androidx.lifecycle.MutableLiveData
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.core.Account
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.GlobalState
import org.linphone.core.admin.AdminAccountBadge
import org.linphone.core.admin.AdminApiClient
import org.linphone.core.admin.AdminEndpointResolver
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.tools.Log
import org.linphone.ui.GenericViewModel
import org.linphone.ui.main.model.AccountModel
import org.linphone.ui.main.model.ShortcutModel
import org.linphone.utils.Event
import java.util.concurrent.Executors

class DrawerMenuViewModel
    @UiThread
    constructor() : GenericViewModel() {
    companion object {
        private const val TAG = "[Drawer Menu ViewModel]"
    }

    val accounts = MutableLiveData<ArrayList<AccountModel>>()

    val hideAddAccount = MutableLiveData<Boolean>()

    val hideRecordings = MutableLiveData<Boolean>()

    val hideSettings = MutableLiveData<Boolean>()

    val showAdminMenu = MutableLiveData(false)

    val shortcuts = MutableLiveData<ArrayList<ShortcutModel>>()

    val hideQuitButton = MutableLiveData<Boolean>()

    val showPromoMenu = MutableLiveData<Boolean>()

    val startAssistantEvent: MutableLiveData<Event<Boolean>> by lazy {
        MutableLiveData()
    }

    val closeDrawerEvent: MutableLiveData<Event<Boolean>> by lazy {
        MutableLiveData()
    }

    val openAccountProfileEvent: MutableLiveData<Event<AccountModel>> by lazy {
        MutableLiveData()
    }

    val defaultAccountChangedEvent: MutableLiveData<Event<String>> by lazy {
        MutableLiveData()
    }

    val openLinkInBrowserEvent: MutableLiveData<Event<String>> by lazy {
        MutableLiveData()
    }

    private val adminProbeExecutor = Executors.newSingleThreadExecutor()

    /** Кэш последней пробы админки: см. [scheduleAdminMenuProbe]. */
    private var lastProbeKey: String? = null
    private var lastProbeWasAdmin: Boolean = false
    private var lastProbeFailedAt: Long = 0L

    /** Как часто повторять неудачную пробу админки. */
    private val probeRetryDelayMs = 10 * 60 * 1000L

    private val coreListener = object : CoreListenerStub() {
        @WorkerThread
        override fun onDefaultAccountChanged(core: Core, account: Account?) {
            if (account == null) {
                Log.w("$TAG Default account is now null!")
                showAdminMenu.postValue(false)
            } else {
                Log.i(
                    "$TAG Account [${account.params.identityAddress?.asStringUriOnly()}] has been set as default"
                )
                for (model in accounts.value.orEmpty()) {
                    model.isDefault.postValue(model.account == account)
                }
                defaultAccountChangedEvent.postValue(
                    Event(account.params.identityAddress?.asStringUriOnly() ?: "")
                )
                scheduleAdminMenuProbe()
            }
        }

        @WorkerThread
        override fun onAccountAdded(core: Core, account: Account) {
            Log.i(
                "$TAG Account [${account.params.identityAddress?.asStringUriOnly()}] has been added to the Core"
            )
            computeAccountsList()
        }

        @WorkerThread
        override fun onAccountRemoved(core: Core, account: Account) {
            Log.i(
                "$TAG Account [${account.params.identityAddress?.asStringUriOnly()}] has been removed from the Core"
            )
            computeAccountsList()
        }

        @WorkerThread
        override fun onGlobalStateChanged(core: Core, state: GlobalState?, message: String) {
            if (core.globalState == GlobalState.On) {
                accounts.value.orEmpty().forEach(AccountModel::destroy)

                Log.i("$TAG Global state is [${core.globalState}], reload accounts & shortcuts")
                computeAccountsList()
                computeShortcuts()
            }
        }
    }

    init {
        coreContext.postOnCoreThread { core ->
            core.addListener(coreListener)

            hideRecordings.postValue(corePreferences.disableCallRecordings)
            hideSettings.postValue(corePreferences.hideSettings)
            showPromoMenu.postValue(corePreferences.printLogsInLogcat)

            checkIfKeepAliveServiceIsEnabled()

            computeAccountsList()
            computeShortcuts()
        }
    }

    @UiThread
    override fun onCleared() {
        coreContext.postOnCoreThread { core ->
            core.removeListener(coreListener)
            accounts.value.orEmpty().forEach(AccountModel::destroy)
        }

        super.onCleared()
    }

    @UiThread
    fun closeDrawerMenu() {
        closeDrawerEvent.value = Event(true)
    }

    @UiThread
    fun addAccount() {
        startAssistantEvent.value = Event(true)
    }

    @UiThread
    fun updateAccountsList() {
        coreContext.postOnCoreThread {
            computeAccountsList()
        }
    }

    @UiThread
    fun refreshAccountsNotificationsCount() {
        coreContext.postOnCoreThread {
            for (model in accounts.value.orEmpty()) {
                model.computeNotificationsCount()
            }
        }
    }

    @WorkerThread
    fun checkIfKeepAliveServiceIsEnabled() {
        val useKeepAliveService = corePreferences.keepServiceAlive
        hideQuitButton.postValue(!useKeepAliveService)
        if (useKeepAliveService) {
            Log.i("$TAG Keep alive service is enabled, do not hide quit button")
        }
    }

    @WorkerThread
    private fun computeAccountsList() {
        accounts.value.orEmpty().forEach(AccountModel::destroy)

        val list = arrayListOf<AccountModel>()
        for (account in coreContext.core.accountList) {
            val model = AccountModel(account) { model ->
                // onClicked
                openAccountProfileEvent.postValue(Event(model))
            }
            list.add(model)

            if (account == coreContext.core.defaultAccount) {
                defaultAccountChangedEvent.postValue(
                    Event(account.params.identityAddress?.asStringUriOnly() ?: "")
                )
            }
        }
        accounts.postValue(list)

        val maxAccount = corePreferences.maxAccountsCount
        val accountsCount = list.size
        val maxAccountsReached = maxAccount in 1..accountsCount
        if (maxAccountsReached) {
            Log.w(
                "$TAG Max number of allowed accounts reached [$maxAccount], hiding add account button"
            )
        }
        hideAddAccount.postValue(maxAccountsReached)
        scheduleAdminMenuProbe()
    }

    /** Show drawer Admin when default account can login as role=admin. */
    @WorkerThread
    private fun scheduleAdminMenuProbe() {
        val account = coreContext.core.defaultAccount
        if (account == null) {
            showAdminMenu.postValue(false)
            return
        }
        val identity = account.params.identityAddress
        val domain = identity?.domain.orEmpty()
        val login = identity?.username.orEmpty()
        if (AdminAccountBadge.isAdminSipUsername(login) || AdminAccountBadge.isAdminAccount(account)) {
            showAdminMenu.postValue(true)
            return
        }
        val password = account.findAuthInfo()?.password.orEmpty()
        // URL всегда по умолчанию; каталог нужен только для dial IP наших доменов.
        val entry = DomainCatalogController.loadEntry(domain)
        val endpoint = AdminEndpointResolver.forAccount(domain, entry)
        if (domain.isBlank() || login.isBlank() || password.isBlank()) {
            showAdminMenu.postValue(false)
            Log.i(
                "$TAG admin probe skip: domain=${domain.isNotBlank()} login=${login.isNotBlank()}" +
                    " password=${password.isNotBlank()} adminUrl=${endpoint.baseUrl}" +
                    " dial=${endpoint.connectHost}" +
                    " primary=${entry?.primaryExternalIp.orEmpty()}"
            )
            return
        }
        // Результат пробы зависит только от (URL, логин, домен, пароль), поэтому с теми же кредами
        // повторять запрос незачем: иначе проба уходит десятками раз за минуту при «мигании»
        // регистрации. Неудачную пробу повторяем не чаще, чем раз в probeRetryDelayMs.
        val probeKey = "${endpoint.trimBase()}|$login@$domain|${password.hashCode()}"
        val now = System.currentTimeMillis()
        if (probeKey == lastProbeKey &&
            (lastProbeWasAdmin || now - lastProbeFailedAt < probeRetryDelayMs)
        ) {
            Log.i("$TAG admin probe cached for $login@$domain (admin=$lastProbeWasAdmin)")
            showAdminMenu.postValue(lastProbeWasAdmin)
            return
        }
        Log.i("$TAG admin probe start $login@$domain url=${endpoint.baseUrl} dial=${endpoint.connectHost}")
        adminProbeExecutor.execute {
            when (val r = AdminApiClient.login(endpoint, domain, login, password)) {
                is AdminApiClient.Result.Ok -> {
                    val isAdmin = r.value.second.role == "admin"
                    val sipIdentity = account.params.identityAddress?.asStringUriOnly().orEmpty()
                    AdminAccountBadge.cacheAdminRole(sipIdentity, isAdmin)
                    for (model in accounts.value.orEmpty()) {
                        AdminAccountBadge.bindIsAdmin(model.isAdminAccount, model.account)
                    }
                    lastProbeKey = probeKey
                    lastProbeWasAdmin = isAdmin
                    lastProbeFailedAt = 0L
                    showAdminMenu.postValue(isAdmin)
                    Log.i("$TAG admin menu visible=$isAdmin for $login@$domain")
                }
                is AdminApiClient.Result.Err -> {
                    lastProbeKey = probeKey
                    lastProbeWasAdmin = false
                    lastProbeFailedAt = now
                    showAdminMenu.postValue(false)
                    Log.i("$TAG admin probe: ${r.message}")
                }
            }
        }
    }

    @WorkerThread
    private fun computeShortcuts() {
        val config = coreContext.core.config
        val shortcutsList = arrayListOf<ShortcutModel>()
        val shortcutsCount = config.getInt("ui", "shortcut_count", 0)
        if (shortcutsCount > 0) {
            Log.i("$TAG Found [$shortcutsCount] shortcuts to display")
            for (i in 0 until shortcutsCount) {
                val key = "shortcut_$i"
                val label = config.getString(key, "name", "").orEmpty()
                val iconUrl = config.getString(key, "icon", "").orEmpty()
                val linkUrl = config.getString(key, "link", "").orEmpty()
                val shortcutModel = ShortcutModel(
                    label,
                    iconUrl,
                    linkUrl
                ) { link ->
                    openLinkInBrowserEvent.postValue(Event(link))
                }
                shortcutsList.add(shortcutModel)
            }
        }
        shortcuts.postValue(shortcutsList)
    }
}
