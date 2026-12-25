package com.signalradar.app.scan

/** Whether the GATT explorer can open a Bluetooth device, and what to tell the user when it can't. */
data class GattAccess(
    val open: Boolean,
    /** Why it can't be opened, and what to do about it. */
    val reason: String? = null,
    val next: String? = null,
    /** Worth letting the user try anyway, because the device may have changed its mind. */
    val canTry: Boolean = false,
) {
    companion object {
        /** [twin]: the same address heard over the other kind of Bluetooth. Null for things that aren't Bluetooth. */
        fun of(d: Device, twin: Device?, paired: Boolean): GattAccess? = when (d.source) {
            Source.BLE ->
                if (d.connectable != false || paired) GattAccess(true)
                else GattAccess(
                    false, "It's only broadcasting right now and isn't accepting connections.",
                    "Wake it up or press its button, disconnect it from any other phone or app, then look again.", canTry = true,
                )
            Source.CLASSIC ->
                if (twin?.source == Source.BLE || d.connectable == true) GattAccess(true)
                else GattAccess(
                    false, "It uses classic Bluetooth, like many speakers and cars. GATT only exists on Bluetooth LE.",
                    "Some gadgets show up twice. Look for an entry with a similar name marked BLE.",
                )
            else -> null
        }
    }
}
