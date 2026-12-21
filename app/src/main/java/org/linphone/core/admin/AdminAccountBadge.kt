/*
 * Admin SIP accounts / catalog role — shared crown badge state for drawer + account list.
 */
package org.linphone.core.admin

import androidx.annotation.WorkerThread
import androidx.lifecycle.MutableLiveData
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.linphone.core.Account
import org.linphone.core.dns.DomainCatalogController
import org.linphone.core.tools.Log

object AdminAccountBadge {
    private const val TAG = "[Admin Badge]"

    private val executor = Executors.newSingleThreadExecutor()
    private val roleCache = ConcurrentHashMap<String, Boolean>()

    fun isAdminSipUsername(username: String?): Boolean =
        username.equals("admin", ignoreCase = true)

    @WorkerThread
    fun isAdminAccount(account: Account): Boolean {
        val identity = account.params.identityAddress?.asStringUriOnly().orEmpty()
        if (identity.isBlank()) return false
        roleCache[identity]?.let { return it }
        val username = account.params.identityAddress?.username.orEmpty()
        if (isAdminSipUsername(username)) {
            roleCache[identity] = true
            return true
        }
        return false
    }

    fun bindIsAdmin(liveData: MutableLiveData<Boolean>, account: Account) {
        val identity = account.params.identityAddress?.asStringUriOnly().orEmpty()
        if (identity.isBlank()) {
            liveData.postValue(false)
            return
        }
        roleCache[identity]?.let {
            liveData.postValue(it)
            return
        }
        val username = account.params.identityAddress?.username.orEmpty()
        if (isAdminSipUsername(username)) {
            roleCache[identity] = true
            liveData.postValue(true)
            return
        }
        liveData.postValue(false)
        scheduleProbe(account, identity, liveData)
    }

    fun invalidate(identity: String) {
        roleCache.remove(identity)
    }

    fun invalidateAll() {
        roleCache.clear()
    }

    fun cacheAdminRole(identity: String, isAdmin: Boolean) {
        if (identity.isNotBlank()) {
            roleCache[identity] = isAdmin
        }
    }

    private fun scheduleProbe(
        account: Account,
        identity: String,
        liveData: MutableLiveData<Boolean>
    ) {
        val domain = account.params.identityAddress?.domain.orEmpty()
        val login = account.params.identityAddress?.username.orEmpty()
        val password = account.findAuthInfo()?.password.orEmpty()
        // URL всегда по умолчанию; каталог нужен только для dial IP наших доменов.
        val entry = DomainCatalogController.loadEntry(domain)
        val endpoint = AdminEndpointResolver.forAccount(domain, entry)
        if (domain.isBlank() || login.isBlank() || password.isBlank()) {
            return
        }
        executor.execute {
            when (val r = AdminApiClient.login(endpoint, domain, login, password)) {
                is AdminApiClient.Result.Ok -> {
                    val isAdmin = r.value.second.role == "admin"
                    roleCache[identity] = isAdmin
                    liveData.postValue(isAdmin)
                    Log.i("$TAG $identity role=${r.value.second.role} crown=$isAdmin")
                }
                is AdminApiClient.Result.Err -> {
                    Log.i("$TAG probe skip $identity: ${r.message}")
                }
            }
        }
    }
}
