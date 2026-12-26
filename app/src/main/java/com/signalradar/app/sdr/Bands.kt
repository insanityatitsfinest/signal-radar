package com.signalradar.app.sdr

/** What sort of thing a band carries, which decides how much a steady signal there stands out. */
enum class Use { BROADCAST, VOICE, PHONE, TOWER, GADGET, WIRELESS, AIR, SPACE, OTHER }

/** A band and what usually lives there, for the United States. */
class Band(val fromMHz: Double, val toMHz: Double, val name: String, val about: String, val use: Use)

object Bands {
    private fun b(from: Double, to: Double, name: String, about: String, use: Use) = Band(from, to, name, about, use)

    /** In order, without gaps between neighbours that matter. United States allocations, in everyday words. */
    val all = listOf(
        b(0.0, 0.53, "Long wave", "Navigation beacons, and hum from power supplies.", Use.OTHER),
        b(0.53, 1.71, "AM radio", "AM radio stations.", Use.BROADCAST),
        b(1.71, 26.96, "Shortwave", "Shortwave stations, ham radio, and noise from chargers and LED lamps. Needs a long antenna.", Use.OTHER),
        b(26.96, 27.41, "CB radio", "CB radio, and some older toys and remotes.", Use.VOICE),
        b(27.41, 43.0, "Low band two-way radio", "Some fire, highway and business radios.", Use.VOICE),
        b(43.0, 50.0, "Old cordless phones", "Older cordless phones, baby monitors and walkie-talkies.", Use.GADGET),
        b(50.0, 54.0, "Ham radio (6 m)", "Ham radio.", Use.VOICE),
        b(54.0, 72.0, "TV channels 2 to 4", "Digital TV stations.", Use.BROADCAST),
        b(72.0, 76.0, "Hobby and hearing aids", "Model aircraft remotes and listening systems in theatres.", Use.GADGET),
        b(76.0, 88.0, "TV channels 5 and 6", "Digital TV stations.", Use.BROADCAST),
        b(88.0, 108.0, "FM radio", "FM radio stations. Simple FM bugs also use this band.", Use.BROADCAST),
        b(108.0, 137.0, "Aircraft radio", "Pilots, towers and navigation beacons.", Use.AIR),
        b(137.0, 138.0, "Weather satellites", "Satellites passing overhead.", Use.SPACE),
        b(138.0, 144.0, "Military radio", "Military two-way radio.", Use.VOICE),
        b(144.0, 148.0, "Ham radio (2 m)", "Ham radio.", Use.VOICE),
        b(148.0, 162.4, "Business and safety radio", "Business, fire, police, railroad and marine radios.", Use.VOICE),
        b(162.4, 162.56, "Weather radio", "NOAA weather radio, on all the time.", Use.BROADCAST),
        b(162.56, 174.0, "Government radio", "Federal two-way radio, and some wireless microphones.", Use.VOICE),
        b(174.0, 216.0, "TV channels 7 to 13", "Digital TV stations, and wireless microphones.", Use.BROADCAST),
        b(216.0, 225.0, "Ham radio and hearing aids", "Ham radio and listening systems.", Use.VOICE),
        b(225.0, 300.0, "Military aircraft", "Military aircraft radio.", Use.AIR),
        b(300.0, 328.0, "Key fobs and garage doors (315)", "Car keys, tire sensors, garage remotes and alarm sensors. They send short chirps, not steady signals.", Use.GADGET),
        b(328.0, 336.0, "Landing guidance", "Aircraft landing systems near airports.", Use.AIR),
        b(336.0, 400.0, "Garage doors and alarm sensors", "Garage remotes near 390 and door sensors near 345. Also military aircraft.", Use.GADGET),
        b(400.0, 420.0, "Weather balloons and government", "Weather balloons, medical implants and federal radios.", Use.OTHER),
        b(420.0, 450.0, "Gadgets (433) and ham radio", "Weather stations, remotes, tire sensors and imported gadgets near 433.92. Also ham radio.", Use.GADGET),
        b(450.0, 470.0, "Walkie-talkies and business radio", "FRS and GMRS walkie-talkies, business and safety radios.", Use.VOICE),
        b(470.0, 608.0, "TV channels 14 to 36", "Digital TV stations, and wireless microphones.", Use.BROADCAST),
        b(608.0, 617.0, "Hospital monitors", "Hospital heart monitors and some wireless microphones.", Use.OTHER),
        b(617.0, 652.0, "Cell towers (600)", "Cell towers talking to phones.", Use.TOWER),
        b(652.0, 663.0, "Wireless microphones", "Wireless microphones.", Use.GADGET),
        b(663.0, 716.0, "Phones and cell gadgets (600 and 700)", "Phones, trackers and cell cameras talking to a tower. Strong here means one is close.", Use.PHONE),
        b(716.0, 768.0, "Cell towers (700)", "Cell towers talking to phones.", Use.TOWER),
        b(768.0, 776.0, "Safety radio (700)", "Police and fire radio towers.", Use.VOICE),
        b(776.0, 798.0, "Phones and cell gadgets (700)", "Phones, trackers and cell cameras talking to a tower. Strong here means one is close.", Use.PHONE),
        b(798.0, 824.0, "Safety radio (800)", "Police, fire and business radios.", Use.VOICE),
        b(824.0, 849.0, "Phones and cell gadgets (850)", "Phones, trackers and cell cameras talking to a tower. Strong here means one is close.", Use.PHONE),
        b(849.0, 869.0, "Safety radio towers (800)", "Police, fire and business radio towers.", Use.VOICE),
        b(869.0, 894.0, "Cell towers (850)", "Cell towers talking to phones.", Use.TOWER),
        b(894.0, 902.0, "Business radio (900)", "Business and utility radios.", Use.VOICE),
        b(902.0, 928.0, "Gadgets (900)", "Smart meters, LoRa, toll tags, Z-Wave, cordless phones and older wireless cameras.", Use.GADGET),
        b(928.0, 960.0, "Pagers and links (930)", "Pager towers and radio links.", Use.TOWER),
        b(960.0, 1215.0, "Aircraft beacons", "Airplanes announcing themselves at 1090, and navigation. Some imported wireless cameras also sit at 1080 to 1200.", Use.AIR),
        b(1215.0, 1240.0, "GPS", "GPS satellites, too weak to see here.", Use.SPACE),
        b(1240.0, 1300.0, "Ham radio (1.2 GHz)", "Ham radio, and 1.2 GHz wireless cameras. Normally quiet.", Use.GADGET),
        b(1300.0, 1400.0, "Long-range radar", "Air traffic radar. Some imported wireless cameras use up to 1360.", Use.AIR),
        b(1400.0, 1525.0, "Test links", "Aircraft testing and radio astronomy. Normally quiet.", Use.OTHER),
        b(1525.0, 1670.0, "Satellites and GPS", "Satellite phones and GPS.", Use.SPACE),
        b(1670.0, 1710.0, "Weather satellites", "Weather satellites and balloons.", Use.SPACE),
        b(1710.0, 1780.0, "Phones and cell gadgets (1700)", "Phones, trackers and cell cameras talking to a tower. Strong here means one is close.", Use.PHONE),
        b(1780.0, 1850.0, "Government links", "Government radio links.", Use.OTHER),
        b(1850.0, 1920.0, "Phones and cell gadgets (1900)", "Phones, trackers and cell cameras talking to a tower. Strong here means one is close.", Use.PHONE),
        b(1920.0, 1930.0, "Cordless phones and baby monitors", "DECT cordless phones, baby monitors and wireless headsets.", Use.GADGET),
        b(1930.0, 2020.0, "Cell towers (1900)", "Cell towers talking to phones.", Use.TOWER),
        b(2020.0, 2110.0, "TV news links", "TV news vans and satellite control.", Use.OTHER),
        b(2110.0, 2200.0, "Cell towers (2100)", "Cell towers talking to phones.", Use.TOWER),
        b(2200.0, 2305.0, "Space links", "Satellites and aircraft testing.", Use.SPACE),
        b(2305.0, 2400.0, "Satellite radio and cell", "SiriusXM and some cell towers.", Use.BROADCAST),
        b(2400.0, 2484.0, "Wi-Fi and Bluetooth (2.4 GHz)", "Wi-Fi, Bluetooth, drones, baby monitors, wireless cameras and microwave ovens.", Use.WIRELESS),
        b(2484.0, 2496.0, "Satellite phones", "Globalstar satellites.", Use.SPACE),
        b(2496.0, 2690.0, "5G and LTE (2.5 GHz)", "Cell towers and phones take turns on the same frequencies.", Use.TOWER),
        b(2690.0, 3100.0, "Airport and weather radar", "Short, strong radar pulses.", Use.AIR),
        b(3100.0, 3450.0, "Military radar", "Military radar.", Use.AIR),
        b(3450.0, 3980.0, "5G (3.5 GHz)", "5G towers and phones, and private networks.", Use.TOWER),
        b(3980.0, 4400.0, "Satellites and altimeters", "Satellite dishes and aircraft altimeters.", Use.SPACE),
        b(4400.0, 5150.0, "Government and safety links", "Government links and public safety broadband.", Use.OTHER),
        b(5150.0, 5725.0, "Wi-Fi (5 GHz)", "Wi-Fi, and weather radar near 5600.", Use.WIRELESS),
        b(5725.0, 5895.0, "Wi-Fi, drones and video (5.8 GHz)", "Wi-Fi, drones, and analog video from cameras and racing drones.", Use.WIRELESS),
        b(5895.0, 5925.0, "Cars", "Cars talking to each other.", Use.GADGET),
        b(5925.0, 7125.0, "Wi-Fi 6E", "Newer Wi-Fi. The HackRF hears the bottom part.", Use.WIRELESS),
    )

    private val elsewhere = Band(0.0, 0.0, "Other", "Nothing in particular is known to live here.", Use.OTHER)

    fun at(hz: Long): Band { val m = hz / 1e6; return all.firstOrNull { m >= it.fromMHz && m < it.toMHz } ?: elsewhere }

    fun frequency(hz: Long): String = when {
        hz >= 1_000_000_000 -> "%.4f".format(java.util.Locale.US, hz / 1e9).trimEnd('0').trimEnd('.') + " GHz"
        else -> "%.2f".format(java.util.Locale.US, hz / 1e6).trimEnd('0').trimEnd('.') + " MHz"
    }

    fun width(hz: Long): String = if (hz >= 950_000) "%.1f MHz".format(java.util.Locale.US, hz / 1e6) else "${(hz / 1000).coerceAtLeast(1)} kHz"
}

/** Ready-made places to look. */
enum class Look(val label: String, val about: String, val spans: List<Span>) {
    EVERYTHING("Everything", "1 MHz to 6 GHz, about once a second", listOf(Span(0, 6000))),
    CAMERAS("Cameras and bugs", "Where wireless cameras, FM bugs and transmitters usually sit",
        listOf(Span(60, 180), Span(300, 480), Span(900, 940), Span(1080, 1380), Span(2400, 2500), Span(5640, 5960))),
    CELL("Cell gadgets", "Phones, trackers and cell cameras talking to a tower",
        listOf(Span(660, 720), Span(776, 796), Span(820, 860), Span(1700, 1780), Span(1840, 1920))),
    GADGETS("Remotes and sensors", "Key fobs, garage doors, weather stations and smart meters", listOf(Span(300, 460), Span(860, 940))),
    WIFI24("2.4 GHz", "Wi-Fi, Bluetooth and everything else that shares it", listOf(Span(2400, 2500))),
    WIFI58("5 GHz", "Wi-Fi, drones and analog video", listOf(Span(5140, 5960))),
    CUSTOM("Your own", "Pick from and to", emptyList()),
}
