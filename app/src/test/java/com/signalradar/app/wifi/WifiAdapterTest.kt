package com.signalradar.app.wifi

import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.Random
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

/** The Wi-Fi adapter code against pretend adapters. What a real driver writes to the same pretend adapter was recorded beforehand. */
class WifiAdapterTest {
    private fun hex(s: String) = s.filter { it != ' ' }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val ap = "00 11 22 AA BB 01"; private val cam = "B0 C5 54 01 02 03"; private val all = "FF FF FF FF FF FF"
    private fun beacon(name: String, channel: Int) = hex("80 00 00 00 $all $ap $ap 00 00") + ByteArray(8) + hex("64 00 11 00") + byteArrayOf(0, name.length.toByte()) + name.toByteArray() + byteArrayOf(3, 1, channel.toByte())
    /** A camera sending to its access point, with some contents that must never matter. */
    private val video = hex("88 41 00 00 $ap $cam $ap 00 00 00 00") + ByteArray(200) { it.toByte() }

    // ---- MT7612U

    /** What a maker could have stored in one. The address is made up. */
    private fun rom() = ByteArray(512).also { b ->
        fun w(at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte() }
        w(0, 0x7612); hex("00 11 22 33 44 55").copyInto(b, 4)
        w(0x34, 0x0322); w(0x36, 0x2000); w(0x42, 0x0200); w(0x3A, 0x0025); w(0x9E, 0x2183)
        w(0x44, 0x0C0A); w(0x46, 0xC283); w(0x48, 0x0E00); w(0x4A, 0x81C4); w(0x4C, 0x1000); w(0xF8, 0x9A00); w(0xFA, 0x1234); w(0xFC, 0xFFAB); w(0xFE, 0x00D9); w(0x138, 0x0045)
    }

    /** Left out on purpose: sending power and timing, an address of its own, automatic answers and beacons. */
    private val sendingOnly = Regex("^4006 0000 (1404|1008|100c|1010|1014|109[048c]|10[abc][048c]|1114|041c|042[048]|2714|1344|1004|1400|13a[048c]|122[8c]|121[48c]|1220|13c0|133[04]|1100|13b0|131[48c]|132[04]|13d[48c]) ")

    @Test fun mt7612uDoesWhatTheLinuxDriverDoes() {
        val fake = FakeMt7612u(rom = rom()); val radio = Mt7612u(fake)
        radio.open()
        for (c in listOf(1, 6, 11, 36, 100, 149)) { fake.log += "CHAN $c"; radio.tune(c) }
        val ours = ArrayList<String>()
        for (l in fake.log) {
            val line = if (l[0] == 'B') l.replace(Regex("^(B \\d+ 0800.)."), "$1x") else if (l[0] == 'C' && l[1] == ' ') l.drop(2).let { it.take(2) + it.drop(3) }.trimEnd() else l
            if (sendingOnly.containsMatchIn(line)) continue
            // The band is set in fewer steps than Linux does. Only the outcome counts.
            if (line.startsWith("4006 0000 132c") && ours.lastOrNull()?.startsWith("4006 0000 132c") == true) ours.removeAt(ours.size - 1)
            ours += line
        }
        val linux = javaClass.getResourceAsStream("/wifi/mt7612u-writes.txt")!!.bufferedReader().readLines()
        for (i in linux.indices) assertEquals("step $i", linux[i], ours.getOrNull(i))
        assertEquals(linux.size, ours.size)
        assertTrue(fake.silent); assertTrue(fake.listening); assertFalse(fake.lockedUp)
        radio.close(); fake.close()
        assertFalse("receiver off before the reading stops", fake.lockedUp)
    }

    @Test fun mediatekFilesAreUnchanged() {
        for ((f, sum) in mapOf("mt7662.bin" to "f7e52492f58088cae50e51a54cca68e4abc5b74f7d0b6b731dbb4c04465a94b6", "mt7662_rom_patch.bin" to "6f0e871268f6e4d99196d90d89bcc09fe493d010366260a2cfcaa5dd66095f8c")) {
            val b = Mt7612u::class.java.getResourceAsStream("/wifi/firmware/$f")!!.readBytes()
            assertEquals(f, sum, MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) })
        }
        val terms = Mt7612u::class.java.getResourceAsStream("/wifi/LICENSE.txt")!!.readBytes().decodeToString()
        for (s in listOf("Copyright (c) 2013, Ralink", "No reverse engineering", "Felix Fietkau", "The Clear BSD License", "Andriy Voskoboinyk")) assertTrue(s, s in terms)
    }

    @Test fun mt7612uStrengthUsesTheMakersCorrections() {
        // Channel to what Linux worked out: correction of either antenna, and the amplifier
        for ((c, fix) in mapOf(1 to intArrayOf(-3, 2, -10), 36 to intArrayOf(4, -1, -12), 100 to intArrayOf(4, -1, -14), 149 to intArrayOf(4, -1, -16))) {
            val fake = FakeMt7612u(rom = rom()); val radio = Mt7612u(fake)
            radio.open(); radio.tune(c)
            val b = fake.pack(FakeRealtek.OnAir(c, -70, 1, false, video)); b[17] = -128
            var got: Int? = null; radio.frames(b, b.size) { got = it.rssi }
            assertEquals("channel $c", -70 + fix[0] - fix[2], got)
            b[16] = -128; b[17] = -70; radio.frames(b, b.size) { got = it.rssi }
            assertEquals("channel $c, other antenna", -70 + fix[1] - fix[2], got)
        }
    }

    @Test fun mt7612uGetsGoingAgainAfterAnAppWasStoppedHalfway() {
        val fake = FakeMt7612u(seed = 4); fake.stuck = 1
        Mt7612u(fake).run { open(); tune(6) }
        assertTrue(fake.listening)
    }

    @Test fun mt7612uListensAgainAfterARest() {
        val fake = FakeMt7612u(); fake.air = listOf(FakeRealtek.OnAir(6, -50, 100, false, beacon("Home", 6)))
        repeat(3) {
            val radio = Mt7612u(fake); radio.open(); radio.tune(6)
            assertTrue(fake.listening); assertTrue(fake.silent)
            var got = 0; val b = ByteArray(4096); val end = System.currentTimeMillis() + 300
            while (System.currentTimeMillis() < end) { val n = fake.read(b, 5); radio.frames(b, n) { got++ } }
            assertTrue("round $it: $got", got > 10)
            radio.close(); fake.close()
            assertFalse(fake.listening); assertFalse(fake.lockedUp)
        }
    }

    @Test fun mt7612uTurnsAwayAnotherChipAndNoticesUnplugging() {
        val e = assertThrows(IOException::class.java) { Mt7612u(FakeMt7612u(version = 0x76100002)).open() }
        assertTrue(e.message!!, "7610" in e.message!!)
        val fake = FakeMt7612u(); val radio = Mt7612u(fake); radio.open(); fake.gone = true
        assertThrows(IOException::class.java) { radio.tune(6) }
        radio.close() // must not throw
    }

    @Test fun mt7612uOnlyPassesOnWholeUndamagedFrames() {
        val fake = FakeMt7612u(); val radio = Mt7612u(fake); radio.open(); radio.tune(6)
        val on = FakeRealtek.OnAir(6, -50, 1, false, beacon("Home", 6))
        fun count(b: ByteArray, n: Int = b.size): Int { var k = 0; radio.frames(b, n) { k++ }; return k }
        assertEquals(1, count(fake.pack(on)))
        assertEquals("damaged", 0, count(fake.pack(on, 0x100)))
        var strength: Int? = 0; radio.frames(fake.pack(on, 0x8000), 200) { strength = it.rssi }
        assertNull("inside a burst the strength isn't known", strength)
        val whole = fake.pack(on)
        for (n in 0 until whole.size - 4) assertEquals(0, count(whole, n))
        val r = Random(3); repeat(20_000) { val b = ByteArray(r.nextInt(300)); r.nextBytes(b); if (b.size > 2) { b[0] = (r.nextInt(75) * 4).toByte(); b[1] = 0 }
            radio.frames(b, b.size) { f -> assertTrue(f.from + f.size <= b.size); AirFrames.frame(f.data, f.from, f.size, f.rssi, null, 6) } }
    }

    // ---- Realtek

    @Test fun realtekChipsGetWhatFreeBsdsDriverGivesThem() {
        val rom = ByteArray(1024) { -1 }; Base64.getDecoder().decode("AGUH4IELNNUdEPOhcB6MQ5kTILTOA5owD6LgQPuxzNxqKI2aUOnhxV+ozR6msCus5MVsqyYJwNfwdKUy7QGR0GkkcgWhFS5MDyjOysdFtrcvI6TFXVtPIJwKjvXaL4uRryNbqUuxzyCOsA1fMehErg8+2G4vPdgFTzC1/r4fvszt328zMlUrte88BqtyWC9JZq2RQq9D6O0VoA9Tw03CEC9WR5LV9k9dMP9vVL+xB2Ue7a9TB2XtPy9mi72ypU9iDkRrLRhrj2vgt89uJjDva9paL3jXumKy0RFvdOqUk9/YNQ==").copyInto(rom)
        // Which registers only matter for sending differs between the older and the newer chips.
        val always = Regex("^W[124] (061[0-5]|070[0-5]|0522) "); val old = Regex("^W4 0(e0[04]|e1[048c]|e08|83[048c]|84[8c]|86[8c]) "); val new = Regex("^W4 0([ce][2345][0-9a-f]) ")
        val recorded = mapOf(FakeRealtek.Kind.RTL8192CU to 3857919871, FakeRealtek.Kind.RTL8188EU to 4052007353, FakeRealtek.Kind.RTL8192EU to 1728923027, FakeRealtek.Kind.RTL8812AU to 909936101, FakeRealtek.Kind.RTL8821AU to 3234784753)
        for ((k, sum) in recorded) {
            val fake = FakeRealtek(k, 0x08000000, 77, rom)
            val radio = WifiAdapters.driver(k.vendor, k.product, fake, 3, true) as Realtek
            radio.open()
            for (c in listOf(6, 11, 13, 14, 3) + if (k.dual) listOf(36, 48, 52, 64, 100, 116, 120, 140, 149, 165, 6, 36, 11) else emptyList()) {
                fake.writes += "# chan $c"; radio.tune(c); assertEquals("$k", c, fake.channel)
            }
            for (t in listOf(0, 5, 31, 60, 64, 95, 97, 128, 129, 161, 162, 193, 200, 225, 224, 255, 250)) fake.writes += "S $t ${radio.oldStrengthForTests(t)}"
            val kept = fake.writes.filterNot { always.containsMatchIn(it) || (if (k.dual) new else old).containsMatchIn(it) }
            assertEquals("$k, ${kept.size} steps", sum, CRC32().apply { update((kept.joinToString("\n") + "\n").toByteArray()) }.value)
            assertTrue("$k silent", fake.silent); assertTrue("$k listening", fake.listening)
        }
    }

    @Test fun realtekFramesComeOutWithTheirStrength() {
        for (k in FakeRealtek.Kind.entries) for (old in listOf(true, false)) {
            val fake = FakeRealtek(k); val radio = WifiAdapters.driver(k.vendor, k.product, fake, 2, false)!!
            radio.open(); radio.tune(6)
            fake.air = listOf(FakeRealtek.OnAir(6, -48, 10, old, beacon("Home", 6)), FakeRealtek.OnAir(6, -60, 10, false, video), FakeRealtek.OnAir(1, -40, 10, false, beacon("Elsewhere", 1)))
            val b = fake.bundle(); val got = ArrayList<AirFrame>()
            radio.frames(b, b.size) { f -> AirFrames.frame(f.data, f.from, f.size, f.rssi, null, 6)?.let { got += it } }
            val home = got.first { it.kind == AirFrame.Kind.BEACON }
            assertEquals("$k", "Home", home.name); assertTrue("$k $old ${home.rssi}", home.rssi!! in -52..-44)
            assertTrue("$k", got.any { it.kind == AirFrame.Kind.DATA && it.rssi!! in -61..-59 }); assertFalse(got.any { it.name == "Elsewhere" })
            val r = Random(9); repeat(3000) { val x = ByteArray(r.nextInt(400)); r.nextBytes(x); if (x.size > 4) { x[1] = 0; x[2] = 4 }
                radio.frames(x, x.size) { f -> assertTrue(f.size > 0 && f.from + f.size <= x.size) } }
        }
    }

    // ---- which adapter is it

    @Test fun adaptersAreToldApart() {
        assertEquals("MT7612U", WifiAdapters.look(0x0E8D, 0x7612)!!.chip); assertTrue(WifiAdapters.look(0x0E8D, 0x7612)!!.works)
        for ((v, p) in listOf(0x0BDA to 0x8812, 0x2357 to 0x010C, 0x0BDA to 0x0811, 0x0846 to 0x9053)) assertTrue(WifiAdapters.look(v, p)!!.works)
        for ((v, p) in listOf(0x0CF3 to 0x9271, 0x148F to 0x7601, 0x0E8D to 0x7961)) WifiAdapters.look(v, p)!!.let { assertFalse(it.works); assertTrue(it.why!!, it.chip in it.why!!) }
        assertFalse(WifiAdapters.look(0x1234, 0x5678, "802.11ac WLAN Adapter")!!.works)
        assertNull(WifiAdapters.look(0x1D50, 0x6089, "HackRF One")); assertNull(WifiAdapters.look(0x1234, 0x5678, "USB Keyboard"))
    }

    /** Android opens the app for the adapters in this file, so it has to match. */
    @Test fun androidKnowsTheSameAdapters() {
        val xml = java.io.File("src/main/res/xml/usb_devices.xml").takeIf { it.exists() } ?: java.io.File(System.getProperty("app.dir", "app"), "src/main/res/xml/usb_devices.xml")
        val ids = Regex("vendor-id=\"(\\d+)\" product-id=\"(\\d+)\"").findAll(xml.readText()).map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }.toSet()
        assertTrue((0x1D50 to 0x6089) in ids)
        val adapters = ids - (0x1D50 to 0x6089)
        assertTrue(adapters.all { WifiAdapters.look(it.first, it.second)?.works == true })
        val listed = WifiAdapters::class.java.getResourceAsStream("/wifi/adapters.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() && it[0] != '#' }
            .flatMap { l -> l.split(' ').drop(1).flatMap { g -> g.substringAfter(':').split(',').map { g.substringBefore(':').toInt(16) to it.toInt(16) } } }
        assertEquals(listed.filter { WifiAdapters.look(it.first, it.second)!!.works }.toSet(), adapters)
    }
}
