/*
 * Copyright (c) 2026 XMobile
 *
 * Per-account anti-spam settings screen state. Backed by SpamSettingsStore
 * (EncryptedSharedPreferences, per identity).
 */
package org.linphone.ui.main.settings.viewmodel

import android.app.Application
import androidx.databinding.ObservableBoolean
import androidx.databinding.ObservableField
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import org.linphone.antispam.AntispamSettings
import org.linphone.antispam.SpamSettingsStore

class AntispamSettingsViewModel(
    application: Application,
    private val identity: String
) : AndroidViewModel(application) {

    val callFilterEnabled = ObservableBoolean()
    val callFilterStrict = ObservableBoolean()
    val silentUnknownCallMisses = ObservableBoolean()
    val silentUnknownMessages = ObservableBoolean()

    val deleteDaysText = ObservableField("30")

    private val store: SpamSettingsStore by lazy { SpamSettingsStore(getApplication()) }

    init {
        val settings = store.settingsFor(identity)
        callFilterEnabled.set(settings.callFilterEnabled)
        callFilterStrict.set(settings.callFilterStrictMode)
        silentUnknownCallMisses.set(settings.silentUnknownCallMisses)
        silentUnknownMessages.set(settings.silentUnknownMessages)
        deleteDaysText.set(settings.deleteUnknownUnreadAfterDays.toString())
    }

    fun save() {
        val settings = AntispamSettings(
            callFilterEnabled = callFilterEnabled.get(),
            callFilterStrictMode = callFilterStrict.get(),
            silentUnknownCallMisses = silentUnknownCallMisses.get(),
            silentUnknownMessages = silentUnknownMessages.get(),
            deleteUnknownUnreadAfterDays = parseDays()
        )
        store.save(identity, settings)
    }

    private fun parseDays(): Int {
        val raw = deleteDaysText.get()?.trim().orEmpty()
        return if (raw.isEmpty()) 30 else raw.toIntOrNull()?.coerceIn(0, 365) ?: 30
    }

    class Factory(
        private val application: Application,
        private val identity: String
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(AntispamSettingsViewModel::class.java)) {
                return AntispamSettingsViewModel(application, identity) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
