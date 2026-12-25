package com.signalradar.app.gatt

import android.content.Context
import com.signalradar.app.net.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The user's own names for codes nobody has published. They never leave the phone. */
object GattNotes {
    private val notes by lazy { MutableStateFlow(Prefs.gattNotes()) }
    val all: StateFlow<Map<String, String>> get() = notes

    fun set(ctx: Context, uuid: String, text: String) {
        val clean = text.filterNot { it.isISOControl() }.trim().take(80)
        val next = if (clean.isEmpty()) notes.value - uuid else notes.value + (uuid to clean)
        Prefs.setGattNotes(ctx, next)
        notes.value = next
    }
}
