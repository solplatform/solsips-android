/*
 * Copyright (c) 2026 XMobile
 *
 * Blacklist editor state, backed by SpamSettingsStore (per account identity).
 */
package org.linphone.ui.main.settings.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import org.linphone.antispam.SpamClassifier
import org.linphone.antispam.SpamSettingsStore

class BlacklistViewModel(
    application: Application,
    private val identity: String
) : AndroidViewModel(application) {

    val entries = MutableLiveData<List<String>>()

    private val store: SpamSettingsStore by lazy { SpamSettingsStore(getApplication()) }

    init {
        refresh()
    }

    fun refresh() {
        entries.value = store.blacklist().sorted()
    }

    fun add(value: String) {
        val normalized = SpamClassifier.normalize(value)
        if (normalized.isEmpty()) return
        store.addToBlacklist(normalized)
        refresh()
    }

    fun remove(value: String) {
        store.removeFromBlacklist(value)
        refresh()
    }

    class Factory(
        private val application: Application,
        private val identity: String
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(BlacklistViewModel::class.java)) {
                return BlacklistViewModel(application, identity) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
