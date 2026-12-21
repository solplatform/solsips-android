package org.linphone.antispam

import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-process event bus: fires every time the app-wide blacklist changes.
 * Screens showing blacklist badges (call log, contacts, ...) subscribe and refresh.
 */
object BlacklistChangeNotifier {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun notifyChanged() {
        listeners.forEach { listener ->
            runCatching { listener() }
        }
    }
}
