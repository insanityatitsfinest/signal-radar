package com.signalradar.app.root

import com.signalradar.app.wifi.AirFrame
import com.signalradar.app.wifi.AirFrames
import com.signalradar.app.wifi.AirMap
import org.junit.Assert.*
import org.junit.Test

private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/** Addresses here are from the range set aside for documentation, 00:00:5E:00:53:xx. */
class AirFramesTest {
    // radiotap: flags, rate, channel 2437, signal -52
    private fun radio(dbm: Int, flags: Int = 0) = hex("00 00 0F 00 2E 00 00 00") + flags.toByte() + 2 + hex("85 09 A0 00") + dbm.toByte()
    private val ap = "00 00 5E 00 53 01"; private val phone = "00 00 5E 00 53 02"; private val all = "FF FF FF FF FF FF"

    private fun beacon(name: String, dbm: Int = -52) =
        radio(dbm) + hex("80 00 00 00 $all $ap $ap 00 00") + ByteArray(8) + hex("64 00 11 00") + 0 + name.length.toByte() + name.toByteArray() + hex("03 01 06")

    @Test fun readsABeacon() {
        val f = AirFrames.parse(beacon("Test net"))!!
        assertEquals(AirFrame.Kind.BEACON, f.kind)
        assertEquals("00:00:5E:00:53:01", f.network)
        assertEquals("Test net", f.name); assertEquals(6, f.channel); assertEquals(-52, f.rssi); assertEquals(2437, f.freq); assertEquals(true, f.locked)
    }

    @Test fun skipsDamagedAndCutFrames() {
        assertNull(AirFrames.parse(radio(-50, 0x40) + hex("80 00 00 00 $all $ap $ap 00 00") + ByteArray(20)))
        val whole = beacon("Test net")
        for (n in 0 until whole.size) AirFrames.parse(whole.copyOf(n)) // must not throw
        assertNull(AirFrames.parse(ByteArray(0)))
        assertNull(AirFrames.parse(hex("00 00 FF FF 00 00 00 80")))
    }

    @Test fun readsSeveralAntennaFields() {
        // Two field lists: the second list must not be mistaken for values.
        val b = hex("00 00 11 00 20 00 00 80 20 00 00 00") + (-61).toByte() + (-63).toByte() + hex("00 00 00") + hex("40 00 00 00 $all $phone $all 00 00") + hex("00 04 54 65 73 74")
        val f = AirFrames.parse(b)!!
        assertEquals(AirFrame.Kind.PROBE, f.kind); assertEquals(-61, f.rssi); assertEquals("Test", f.name)
    }

    @Test fun namesCantCarryTricks() {
        assertEquals("abcd", AirFrames.cleanName("ab\u202E\ncd".toByteArray()))
        assertNull(AirFrames.cleanName(ByteArray(8)))
    }

    @Test fun mapLinksGadgetsToTheirNetwork() {
        val m = AirMap()
        m.add(AirFrames.parse(beacon("Test net"))!!, 1000)
        m.add(AirFrames.parse(radio(-70) + hex("08 41 00 00 $ap $phone $ap 00 00") + ByteArray(6))!!, 1100) // gadget to access point
        m.add(AirFrames.parse(radio(-52) + hex("08 42 00 00 $all $ap $phone 00 00") + ByteArray(6))!!, 1200) // to everyone: no new gadget
        assertEquals(setOf("00:00:5E:00:53:01"), m.nets.keys)
        assertEquals(setOf("00:00:5E:00:53:02"), m.users.keys)
        assertEquals("00:00:5E:00:53:01", m.users.values.first().net)
        assertEquals(-70f, m.users.values.first().rssi!!, 0.1f)
    }

    @Test fun noticesAFloodOfDisconnects() {
        val m = AirMap()
        val off = AirFrames.parse(radio(-60) + hex("C0 00 00 00 $all $ap $ap 00 00 07 00"))!!
        assertEquals(7, off.reason)
        repeat(5) { m.add(off, 1000L + it) }
        assertNull(m.kickFlood(2000))
        repeat(40) { m.add(off, 3000L + it) }
        assertEquals("00:00:5E:00:53:01" to 45, m.kickFlood(4000))
        assertNull(m.kickFlood(60_000))
    }

    @Test fun dataIsCutAfterItsAddresses() {
        val data = radio(-60) + hex("88 41 00 00 $ap $phone $ap 00 00 00 00") + ByteArray(400) { 7 }
        assertEquals(15 + 30, RootHelper.header(data, data.size))
        val b = beacon("Test net")
        assertEquals(b.size, RootHelper.header(b, b.size))
    }
}

class HciTest {
    private val gadget = "03 53 00 5E 00 00" // 00:00:5E:00:53:03, sent backwards
    private val connect = hex("04 3E 13 01 00 40 00 00 00 $gadget 18 00 00 00 2A 00 00")
    private fun att(body: String, start: Boolean = true) = hex(body).let { b -> hex("02 40 ${if (start) "20" else "10"}") + (b.size + 4).toByte() + 0 + b.size.toByte() + 0 + 4 + 0 + b }
    private fun HciStory.see(d: ByteArray, received: Boolean = true) = read(HciPacket(1000, received, d))

    @Test fun logComesInPieces() {
        val packets = listOf(HciPacket(1_700_000_000_000, true, connect), HciPacket(1_700_000_000_100, false, hex("01 03 0C 00")))
        val file = HciReader.HEADER + packets.map { HciReader.record(it) }.reduce { a, b -> a + b }
        val r = HciReader()
        val got = file.toList().chunked(7).flatMap { r.feed(it.toByteArray()) }
        assertEquals(2, got.size)
        assertEquals(1_700_000_000_000, got[0].timeMs); assertTrue(got[0].received); assertFalse(got[1].received)
        assertArrayEquals(connect, got[0].data)
        assertTrue(HciReader().also { it.feed(ByteArray(64)) }.broken)
    }

    @Test fun tellsTheStoryOfAValue() {
        val s = HciStory({ if (it == "00:00:5E:00:53:03") "Lamp" else null })
        val up = s.see(connect).single()
        assertEquals("Lamp", up.who); assertEquals("Connected over Bluetooth LE", up.text); assertEquals("Your phone started it.", up.more)
        s.see(att("09 07 10 00 12 11 00 19 2A")) // item 17 is the battery level
        s.see(att("0A 11 00"), false)
        val v = s.see(att("0B 50")).single()
        assertEquals("Read: Battery level", v.text); assertEquals("80%", v.value)
        assertEquals("Live update: Battery level", s.see(att("1B 11 00 4F")).single().text)
        val no = s.see(att("01 12 11 00 03")).single()
        assertEquals(BtKind.PROBLEM, no.kind); assertEquals("Said no: this can't be changed", no.text)
        assertEquals("Disconnected", s.see(hex("04 05 04 00 40 00 13")).single().text)
    }

    @Test fun usesAndroidsOwnListOfItems() {
        val s = HciStory(known = mapOf("00:00:5E:00:53:03" to mapOf(17 to "00002a19-0000-1000-8000-00805f9b34fb")))
        s.see(connect)
        assertEquals("Live update: Battery level", s.see(att("1B 11 00 4F")).single().text)
    }

    @Test fun serialNumbersStayCovered() {
        val s = HciStory(known = mapOf("00:00:5E:00:53:03" to mapOf(17 to "00002a25-0000-1000-8000-00805f9b34fb")))
        s.see(connect); s.see(att("0A 11 00"), false)
        val v = s.see(att("0B 41 42 43 31 32")).single()
        assertFalse((v.value + v.more).contains("ABC12")); assertFalse((v.value + v.more).contains("41 42"))
    }

    @Test fun longValuesArriveInParts() {
        val s = HciStory(known = mapOf("00:00:5E:00:53:03" to mapOf(17 to "00002a24-0000-1000-8000-00805f9b34fb")))
        s.see(connect); s.see(att("0A 11 00"), false)
        assertTrue(s.see(hex("02 40 20 07 00 06 00 04 00 0B 45 41")).isEmpty())
        assertEquals("EA-10", s.see(hex("02 40 10 03 00 2D 31 30")).single().value)
    }

    @Test fun countsBroadcasts() {
        val s = HciStory()
        s.see(hex("04 3E 0C 02 01 00 01 $gadget 00 C5"))
        s.see(hex("04 3E 1A 0D 01 00 00 01 $gadget 01 00 FF 7F C5 00 00 00 00 00 00 00 00 00"))
        assertEquals(2L, s.broadcasts); assertEquals(mapOf("00:00:5E:00:53:03" to 2), s.broadcasters.toMap())
    }

    @Test fun keysAreBlanked() {
        val key = "AA".repeat(16)
        for (d in listOf(
            "04 18 17 $gadget $key 04", "01 0B 04 16 $gadget $key", "01 19 20 1C 40 00 BBBBBBBBBBBBBBBB CCCC $key",
            "01 1A 20 12 40 00 $key", "01 27 20 27 00 $gadget $key $key", "02 40 20 15 00 11 00 06 00 06 $key", "02 40 20 15 00 11 00 06 00 08 $key",
        )) {
            val b = hex(d); val out = HciPrivacy.blank(b)
            assertEquals(b.size, out.size)
            assertFalse(d, out.any { it == 0xAA.toByte() })
        }
        val plain = att("0B AA")
        assertArrayEquals(plain, HciPrivacy.blank(plain))
        for (n in 0..12) HciPrivacy.blank(ByteArray(n) { 4 }); for (n in 0..12) HciPrivacy.blank(ByteArray(n) { 2 }); for (n in 0..12) HciPrivacy.blank(ByteArray(n) { 1 })
    }

    @Test fun cutMessagesNeverCrash() {
        val s = HciStory()
        for (d in listOf(connect, att("09 07 10 00 12 11 00 19 2A"), att("01 12 11 00 03"), hex("04 3E 0C 02 01 00 01 $gadget 00 C5")))
            for (n in 0..d.size) s.see(d.copyOf(n))
    }
}

class SavedFilesTest {
    @Test fun keysNeverLeaveThePairingFile() {
        val file = """
            [Adapter]
            LE_LOCAL_KEY_IRK = 0102030405060708090a0b0c0d0e0f10
            [00:00:5e:00:53:04]
            Name = Test buds
            DevType = 3
            LinkKey = 00112233445566778899aabbccddeeff
            LE_KEY_PENC = 00112233445566778899aabbccddeeff
            LE_KEY_PID = 00112233445566778899aabbccddeeff
            MaxSessionKeySize = 7
            LmpVer = 11
            SomethingNew = 00112233445566778899aabbccddeeff
            [00:00:5e:00:53:05]
            Name = Test car
        """.trimIndent()
        val rows = PairedInfo.pick(file.lineSequence()).toList()
        assertFalse(rows.toString().contains("112233")); assertFalse(rows.toString().contains("0a0b0c")); assertFalse(rows.toString().contains("SomethingNew"))
        val all = PairedInfo.gather(rows)
        assertEquals(listOf("Test buds", "Test car"), all.map { it.name })
        assertTrue(all[0].paired); assertFalse(all[1].paired)
        val plain = all[0].plain().toMap()
        assertEquals("Paired (classic and LE)", plain["Pairing"]); assertEquals("5.2", plain["Bluetooth version"]); assertEquals("Weak (7 of 16 bytes)", plain["Encryption strength"])
    }

    @Test fun readsAndroidsItemList() {
        val base = "0000 1000 8000 00805F9B34FB"
        val one = hex("10 00 00002803 $base 12 00 11 00 00002A19 $base") + ByteArray(0)
        val two = hex("12 00 00002902 $base") + ByteArray(20)
        assertEquals(38, one.size)
        assertEquals(listOf(17 to "00002a19-0000-1000-8000-00805f9b34fb", 18 to "00002902-0000-1000-8000-00805f9b34fb"), GattCache.read(hex("06 00 02 00") + one + two))
        assertTrue(GattCache.read(hex("05 00 02 00") + one + two).isEmpty())
        assertTrue(GattCache.read(ByteArray(3)).isEmpty())
    }
}

class NetTrafficTest {
    private val phone = "00 00 5E 00 53 0A"; private val tv = "00 00 5E 00 53 0B"
    private fun ip(proto: Int, from: String, to: String, body: ByteArray) =
        hex("45 00") + ((20 + body.size) shr 8).toByte() + (20 + body.size).toByte() + hex("00 00 40 00 40") + proto.toByte() + hex("00 00 $from $to") + body
    private fun udp(sp: Int, dp: Int, b: ByteArray) = byteArrayOf((sp shr 8).toByte(), sp.toByte(), (dp shr 8).toByte(), dp.toByte(), ((8 + b.size) shr 8).toByte(), (8 + b.size).toByte(), 0, 0) + b
    private fun tcp(sp: Int, dp: Int, b: ByteArray) = byteArrayOf((sp shr 8).toByte(), sp.toByte(), (dp shr 8).toByte(), dp.toByte()) + ByteArray(8) + hex("50 18 00 00 00 00 00 00") + b
    private fun eth(from: String, ip: ByteArray) = hex("FF FF FF FF FF FF $from 08 00") + ip
    private fun name(s: String) = s.split('.').map { byteArrayOf(it.length.toByte()) + it.toByteArray() }.reduce { a, b -> a + b } + 0
    private val t = NetTraffic { setOf("192.0.2.10") }

    @Test fun namesAServerFromItsLookup() {
        val q = name("example.com")
        t.add(eth(tv, ip(17, "C0 00 02 01", "C0 00 02 0A", udp(53, 4000, hex("00 01 81 80 00 01 00 01 00 00 00 00") + q + hex("00 01 00 01 C0 0C 00 01 00 01 00 00 00 3C 00 04 CB 00 71 05")))), true, 1)
        t.owners = mapOf("6:5000" to 10123)
        t.add(eth(phone, ip(6, "C0 00 02 0A", "CB 00 71 05", tcp(5000, 80, ByteArray(10)))), true, 2)
        val s = t.talks.getValue("203.0.113.5")
        assertEquals("example.com", s.name); assertFalse(s.protectedLink); assertEquals(setOf(10123), s.apps.toSet()); assertTrue(s.sent > 0)
        assertEquals(setOf("example.com"), t.lookups.keys)
    }

    @Test fun namesAServerFromItsHello() {
        val n = "secure.example".toByteArray()
        val sni = hex("00 00") + byteArrayOf(0, (n.size + 5).toByte(), 0, (n.size + 3).toByte(), 0, 0, n.size.toByte()) + n
        val hello = hex("16 03 01 00 60 01 00 00 5C 03 03") + ByteArray(32) + hex("00 00 02 13 01 01 00") + byteArrayOf(0, sni.size.toByte()) + sni
        t.add(eth(phone, ip(6, "C0 00 02 0A", "CB 00 71 06", tcp(5001, 443, hello))), true, 1)
        assertEquals("secure.example", t.talks.getValue("203.0.113.6").name); assertTrue(t.talks.getValue("203.0.113.6").protectedLink)
    }

    @Test fun findsGadgetsThatAnnounceThemselves() {
        val service = name("_googlecast._tcp.local")
        val target = byteArrayOf(9) + "Living TV".toByteArray() + hex("C0 0C")
        t.add(eth(tv, ip(17, "C0 00 02 14", "E0 00 00 FB", udp(5353, 5353, hex("00 00 84 00 00 00 00 01 00 00 00 00") + service + hex("00 0C 00 01 00 00 00 78 00") + target.size.toByte() + target))), true, 1)
        val n = t.neighbours.getValue("00:00:5E:00:53:0B")
        assertEquals("Living TV", n.names.first()); assertEquals("Chromecast or Google TV", n.offers.first()); assertEquals("192.0.2.20", n.address)
    }

    @Test fun strangePacketsNeverCrash() {
        val r = java.util.Random(7)
        repeat(20_000) { val b = ByteArray(r.nextInt(120)); r.nextBytes(b); if (b.size > 24) { b[12] = 8; b[13] = 0; b[14] = 0x45; b[23] = 17; if (b.size > 38) { b[34] = 0x14; b[35] = 0xE9.toByte() } }; t.add(b, true, 1) }
        repeat(20_000) { val b = ByteArray(r.nextInt(80)); r.nextBytes(b); if (b.size > 4) { b[0] = 0; b[2] = 8; b[3] = 0 }; AirFrames.parse(b)?.let { f -> AirMap().add(f, 1) } }
        // A name that points at itself must not hang.
        t.add(eth(tv, ip(17, "C0 00 02 01", "C0 00 02 0A", udp(53, 4000, hex("00 01 81 80 00 01 00 00 00 00 00 00 C0 0C 00 01 00 01")))), true, 1)
    }
}

class RootCommandTest {
    @Test fun onlyFixedWordsReachTheRootShell() {
        val apk = "/data/app/~~aB-1_x==/com.signalradar.app.rooted-Zz9==/base.apk"
        assertEquals("CLASSPATH=$apk app_process /system/bin com.signalradar.app.root.RootHelper scan 10 awake", Root.command(apk, listOf("scan", "10", "awake")))
        for (bad in listOf("a b", "x;reboot", "\$(id)", "`id`", "a|b", "", "../x", "A", "a\nb", "&")) assertThrows(IllegalArgumentException::class.java) { Root.command(apk, listOf("scan", bad)) }
        assertThrows(IllegalArgumentException::class.java) { Root.command("/data/app/x y/base.apk", listOf("check")) }
        assertThrows(IllegalArgumentException::class.java) { Root.command(apk, emptyList()) }
    }

    @Test fun driverMessagesRoundTrip() {
        val m = NetTags.message(28, 5, 9, 2, 1, listOf(NetTags.tag(3, NetTags.u32(12)), NetTags.tag(4, NetTags.text("wlan0"))))
        val r = NetTags.messages(m, m.size).single()
        assertEquals(28, r.type)
        val t = NetTags.read(r.body, 4)
        assertEquals(12, NetTags.int(t[3])); assertEquals("wlan0", String(t[4]!!).trimEnd('\u0000'))
        assertEquals(0, NetTags.messages(m, m.size - 1).size)
    }

    private fun phone(vararg more: String) = PhoneCheck((listOf("android\t15\t35", "kernel\t4.19.325-perf", "pairing file\tyes") + more).map { it.split('\t') })

    @Test fun saysWhatToExpectFromThePhone() {
        val stock = phone("wifi mode switch\t0", "option\tMAC80211\tno", "option\tUSB_SERIAL_CP210X\tyes")
        assertEquals(Fit.MAYBE, stock.verdict(Tool.LISTEN).fit); assertEquals(Fit.YES, stock.verdict(Tool.SCAN).fit)
        assertTrue(stock.verdict(Tool.USB).why.contains("ESP32"))
        assertEquals(Fit.NO, phone("wifi mode switch\tmissing").verdict(Tool.LISTEN).fit)
        assertEquals(Fit.YES, PhoneCheck(listOf(listOf("kernel", "4.19-NetHunter"), listOf("wifi mode switch", "0"))).verdict(Tool.LISTEN).fit)
        // The phone's own chip needs Wi-Fi off, so it never counts as a spare radio.
        assertTrue(phone("wifi mode switch\t0", "wifi\twlan0\tcnss_pci\tcan listen\t0").extraRadios.isEmpty())
        assertEquals(Fit.YES, phone("wifi mode switch\t0", "wifi\twlan1\trtl88XXau\tcan listen\t1").verdict(Tool.LISTEN).fit)
        // The same goes for the chip's other ports, whatever its driver claims.
        assertTrue(phone("wifi mode switch\t0", "wifi\twlan0\tcnss_pci\tcan listen\t0", "wifi\tp2p0\tcnss_pci\tcan listen\t0").extraRadios.isEmpty())
    }

    @Test fun tellsADriverBuiltForListeningFromOneThatIsnt() {
        val with = phone("wifi mode switch\t0", "wifi listening code\tyes"); val without = phone("wifi mode switch\t0", "wifi listening code\tno")
        assertEquals(Fit.MAYBE, with.verdict(Tool.LISTEN).fit); assertTrue(with.verdict(Tool.LISTEN).why.contains("has the listening mode"))
        assertEquals(Fit.NO, without.verdict(Tool.LISTEN).fit); assertTrue(without.listening.startsWith("No"))
        val s = phone("kernel built\t#1 SMP PREEMPT Thu Dec 25 10:00:00 UTC 2026", "wifi mode switch\t0", "wifi listening code\tyes").summary().toMap()
        assertEquals("Thu Dec 25 10:00:00 UTC 2026", s["Kernel built"]); assertEquals("4.19.325-perf", s["Kernel"]); assertEquals("Yes, built into the Wi-Fi driver", s["Wi-Fi listening mode"])
        assertEquals(2, PhoneCheck.impossible(31).size); assertEquals(3, PhoneCheck.impossible(33).size)
    }
}
