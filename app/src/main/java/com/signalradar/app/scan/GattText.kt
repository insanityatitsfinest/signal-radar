package com.signalradar.app.scan

/** Plain-word explanations for the standard Bluetooth codes people are most likely to meet. */
internal object GattText {
    /** Friendlier titles where the official name says little. */
    val serviceNames = mapOf(
        0x1800 to "Basic device info", 0x1801 to "Service list updates", 0x180F to "Battery", 0x1812 to "Keyboard, mouse or controller",
        0x1804 to "Transmit power", 0x1802 to "Find me alert", 0x1803 to "Lost connection alert",
    )

    val services = mapOf(
        0x1800 to "Every Bluetooth LE device has this. It holds the name and the type of device.",
        0x1801 to "Lets the device tell your phone when its list of services changes.",
        0x1802 to "Lets another device make this one beep or flash.",
        0x1803 to "Makes the device alert when the connection drops.",
        0x1804 to "Says how strongly the device transmits.",
        0x1805 to "Shares the current date and time.",
        0x1806 to "Asks for a more exact time.",
        0x1807 to "Says when daylight saving time changes next.",
        0x1808 to "Sends blood glucose readings.",
        0x1809 to "Sends body temperature readings.",
        0x180A to "Holds the maker, model, serial number and versions.",
        0x180D to "Sends live heart rate.",
        0x180E to "Shares a phone's ringer and alert state.",
        0x180F to "Says how much battery is left.",
        0x1810 to "Sends blood pressure readings.",
        0x1811 to "Passes on alerts such as calls and messages.",
        0x1812 to "Sends key presses, movement or button presses.",
        0x1813 to "Helps the device save power while it reconnects.",
        0x1814 to "Sends running speed and steps.",
        0x1815 to "Reads and switches simple inputs and outputs.",
        0x1816 to "Sends cycling speed and pedal rate.",
        0x1818 to "Sends cycling power.",
        0x1819 to "Shares position, speed and heading.",
        0x181A to "Sends readings such as temperature, humidity and pressure.",
        0x181B to "Sends body composition readings, such as body fat.",
        0x181C to "Stores details about the person using it.",
        0x181D to "Sends weight readings.",
        0x181E to "Lets an app remove saved pairings.",
        0x181F to "Sends continuous glucose readings.",
        0x1820 to "Lets the device use internet traffic over Bluetooth.",
        0x1821 to "Shares a position inside a building.",
        0x1822 to "Sends blood oxygen readings.",
        0x1823 to "Lets the device reach websites through another device.",
        0x1824 to "Helps devices agree on a faster kind of connection.",
        0x1825 to "Moves files or other larger data.",
        0x1826 to "Reports from and controls gym equipment.",
        0x1827 to "Adds the device to a Bluetooth mesh, often for lights.",
        0x1828 to "Lets a phone talk to a Bluetooth mesh, often for lights.",
        0x183A to "Reports from and controls an insulin pump.",
        0x183B to "Reports simple states, such as open or closed.",
        0x183C to "Settings for emergency use.",
        0x183E to "Sends activity and movement data.",
        0x1843 to "Controls an audio input, such as a microphone or line-in.",
        0x1844 to "Changes volume and mute.",
        0x1845 to "Balances volume between speakers or earbuds.",
        0x1846 to "Links devices that belong together, like a pair of earbuds.",
        0x1847 to "Reads or sets the device's clock.",
        0x1848 to "Play, pause and track info for one player.",
        0x1849 to "Play, pause and track info.",
        0x184B to "Handles calls for one phone line.",
        0x184C to "Answers and ends calls.",
        0x184D to "Mutes the microphone.",
        0x184E to "Sets up LE Audio sound.",
        0x184F to "Finds audio broadcasts to join.",
        0x1850 to "Says which audio formats it supports.",
        0x1851 to "Announces an audio broadcast.",
        0x1852 to "Announces an audio broadcast.",
        0x1853 to "Marks a device that supports LE Audio.",
        0x1854 to "Hearing aid settings and presets.",
        0x1855 to "Marks support for calls and media over LE Audio.",
        0x1856 to "Announces a public audio broadcast.",
        0x1857 to "Updates an electronic price tag.",
        0x1858 to "Low-delay audio for games.",
        0x185B to "Measures distance between two devices.",
        0x185D to "Reports from smart cookware.",
        0x185E to "Connects to a voice assistant.",
        0x185F to "Connects to a voice assistant.",
        0x1860 to "Sends tire pressure readings.",
    )

    val longServices = mapOf(
        "6e400001-b5a3-f393-e0a9-e50e24dcca9e" to "A simple text link used by many hobby and low-cost gadgets.",
        "00001530-1212-efde-1523-785feabcd123" to "How the device gets new firmware.",
        "8d53dc1d-1db7-4cd3-868b-8a527460aa84" to "Device management, including firmware updates.",
        "7905f431-b5ce-4e99-a40f-4b1e122d00d0" to "Lets accessories show an iPhone's notifications.",
        "89d3502b-0f36-433a-8ef4-c502ad55f8dc" to "Lets accessories control music on an iPhone.",
        "a3c87500-8ed3-4bdf-8a39-a01bebede295" to "Settings for an Eddystone beacon.",
    )

    val characteristicNames = mapOf(
        0x2A01 to "Device type", 0x2A04 to "Connection timing", 0x2A05 to "Service list changed", 0x2AC9 to "Private addresses only",
        0x2AA6 to "Works with private addresses", 0x2A07 to "Transmit power", 0x2A19 to "Battery level", 0x2A29 to "Maker",
        0x2A24 to "Model", 0x2A25 to "Serial number", 0x2A26 to "Firmware version", 0x2A27 to "Hardware version",
        0x2A28 to "Software version", 0x2A50 to "Product ID", 0x2A00 to "Device name", 0x2B29 to "Features your phone supports",
        0x2B3A to "Features the device supports", 0x2B2A to "Service list fingerprint",
    )

    val characteristics = mapOf(
        0x2A00 to "The name it shows other devices.",
        0x2A01 to "What kind of device it says it is.",
        0x2A02 to "Whether its privacy mode is on.",
        0x2A03 to "The address to use when reconnecting.",
        0x2A04 to "How often it would like to talk to your phone.",
        0x2A05 to "Tells your phone to look again when its services change.",
        0x2A06 to "Sets how loud an alert should be.",
        0x2A07 to "How strongly it transmits.",
        0x2A08 to "A date and time.",
        0x2A19 to "How much charge is left.",
        0x2A1C to "A temperature reading.",
        0x2A23 to "An ID for this exact unit.",
        0x2A24 to "The model.",
        0x2A25 to "The number that identifies this exact unit.",
        0x2A26 to "The version of its built-in software.",
        0x2A27 to "The version of the hardware.",
        0x2A28 to "The version of its software.",
        0x2A29 to "The company that made it.",
        0x2A2A to "Regulatory certification details.",
        0x2A2B to "Its clock.",
        0x2A35 to "A blood pressure reading.",
        0x2A37 to "Live heart rate.",
        0x2A38 to "Where it's worn on the body.",
        0x2A39 to "Resets heart rate counters.",
        0x2A46 to "A new alert, such as a call or message.",
        0x2A4A to "Basic facts about a keyboard, mouse or controller.",
        0x2A4B to "Describes its keys and buttons.",
        0x2A4C to "Tells it to sleep or wake.",
        0x2A4D to "Key presses, movement or button presses.",
        0x2A4E to "Switches between simple and full keyboard or mouse mode.",
        0x2A50 to "The company and product numbers, like on a USB device.",
        0x2A53 to "Running speed and steps.",
        0x2A5B to "Cycling speed and pedal rate.",
        0x2A5F to "Live blood oxygen.",
        0x2A63 to "Cycling power.",
        0x2A6D to "Air pressure.",
        0x2A6E to "Temperature.",
        0x2A6F to "Humidity.",
        0x2A98 to "Weight.",
        0x2A9D to "A weight reading.",
        0x2AA6 to "Whether it can recognize phones that change their address.",
        0x2AC9 to "Whether it uses only changing, private addresses once paired. That makes it harder to track.",
        0x2ACC to "What the gym equipment can report.",
        0x2ACD to "Live treadmill numbers.",
        0x2AD2 to "Live exercise bike numbers.",
        0x2B29 to "Where your phone tells the device what it can handle.",
        0x2B2A to "Lets your phone notice when the service list has changed.",
        0x2B3A to "Extra Bluetooth features it can use.",
        0x2B7D to "The current volume and mute state.",
        0x2B7E to "Changes the volume.",
        0x2BC3 to "Whether the microphone is muted.",
    )

    /** Service -> kind of device, most telling first. */
    val types = linkedMapOf(
        0x183A to "Insulin pump", 0x181F to "Glucose monitor", 0x1808 to "Glucose meter", 0x1810 to "Blood pressure monitor",
        0x1822 to "Pulse oximeter", 0x1854 to "Hearing aid", 0x181D to "Scale", 0x181B to "Scale", 0x1826 to "Fitness machine",
        0x1818 to "Cycling sensor", 0x1816 to "Cycling sensor", 0x1814 to "Running sensor", 0x180D to "Heart rate sensor",
        0x1809 to "Thermometer", 0x185D to "Smart cookware", 0x1860 to "Tire pressure sensor", 0x1857 to "Electronic price tag",
        0x1812 to "Keyboard / mouse / controller", 0x184E to "LE Audio device", 0x1850 to "LE Audio device",
        0x1827 to "Bluetooth mesh device", 0x1828 to "Bluetooth mesh device", 0x181A to "Environment sensor",
        0xFFFA to "Drone (Remote ID)",
    )

    /** The type a device reports in its Appearance value. */
    fun appearance(v: Int): String = when (v shr 6) {
        0 -> "Unknown"
        1 -> "Phone"
        2 -> "Computer"
        3 -> "Watch"
        4 -> "Clock"
        5 -> "Display / TV"
        6 -> "Remote control"
        7 -> "Eyeglasses"
        8 -> "Tag"
        9 -> "Keyring"
        10 -> "Media player"
        11 -> "Barcode scanner"
        12 -> "Thermometer"
        13 -> "Heart rate sensor"
        14 -> "Blood pressure monitor"
        15 -> "Keyboard / mouse / controller"
        16 -> "Glucose meter"
        17 -> "Running sensor"
        18 -> "Cycling sensor"
        19 -> "Control device"
        20 -> "Network device"
        21 -> "Sensor"
        22, 31 -> "Light"
        23 -> "Fan"
        24, 25, 27 -> "HVAC"
        26 -> "Humidifier"
        28 -> "Access control / lock"
        29 -> "Motorized device"
        30 -> "Power device"
        32 -> "Window covering"
        33 -> "Audio sink / speaker"
        34 -> "Audio source"
        35 -> "Vehicle"
        36 -> "Appliance"
        37 -> "Earbuds / headphones"
        38 -> "Aircraft / drone"
        39 -> "AV equipment"
        40 -> "Display equipment"
        41 -> "Hearing aid"
        42 -> "Gaming"
        43 -> "Signage"
        49 -> "Pulse oximeter"
        else -> "Category ${v shr 6}"
    }
}
