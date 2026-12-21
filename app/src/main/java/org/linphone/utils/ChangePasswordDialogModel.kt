/*
 * Copyright (c) 2026 XMobile
 *
 * Диалог «Сменить пароль»: текущий пароль вводится вручную. Это нужно, когда на устройстве
 * хранится устаревший пароль (например, его сменили из раздела «Админ» или с другого
 * устройства) — тогда смена через PasswordDialogModel сервером не принимается.
 */
package org.linphone.utils

import androidx.annotation.UiThread
import androidx.lifecycle.MutableLiveData

class ChangePasswordDialogModel
    @UiThread
    constructor() {
    val currentPassword = MutableLiveData<String>()

    val newPassword = MutableLiveData<String>()

    val showCurrentPassword = MutableLiveData<Boolean>()

    val showNewPassword = MutableLiveData<Boolean>()

    val dismissEvent = MutableLiveData<Event<Boolean>>()

    /** Пара: (текущий пароль, новый пароль). */
    val confirmEvent = MutableLiveData<Event<Pair<String, String>>>()

    init {
        showCurrentPassword.value = false
        showNewPassword.value = false
    }

    @UiThread
    fun toggleShowCurrentPassword() {
        showCurrentPassword.value = showCurrentPassword.value == false
    }

    @UiThread
    fun toggleShowNewPassword() {
        showNewPassword.value = showNewPassword.value == false
    }

    @UiThread
    fun dismiss() {
        dismissEvent.value = Event(true)
    }

    @UiThread
    fun confirm() {
        confirmEvent.value = Event(
            Pair(currentPassword.value.orEmpty(), newPassword.value.orEmpty())
        )
    }
}
