package com.signalradar.app.wifi

import com.signalradar.app.sdr.UsbPipe

/** RTL8188CUS, RTL8192CUS and RTL8188RU: the small, older 2.4 GHz sticks. */
class Rtl8192cu(usb: UsbPipe, outPipes: Int) : Realtek(usb, outPipes) {
    override var name = "RTL8188CUS"; private set
    override val channels = LOW
    override val tables by lazy { ChipTables.load("rtl8192cu") }
    override val bundle = 6
    override val step = 128
    override val rateMask = 0x3F
    private var big = false; private var oneSender = false; private var early = false
    private var board = 0; private var amplifier = 0
    private val radio = IntArray(2)

    init { pages = 248; publicPages = 231; receiveBuffer = 0x2800; romSize = 128; longHeaders = false }

    override fun identify(config: Int) {
        big = config and 0x08000000 != 0
        oneSender = big && r4(0x0EC) ushr 22 and 3 == 1
        early = !big && config and 0x00080000 != 0 && config ushr 12 and 15 == 0
        chains = if (big) 2 else 1
    }
    override fun afterRom() { amplifier = romAt(0x1FA) }
    override fun useRom(rom: IntArray) {
        board = rom[0x79] ushr 5
        name = if (big) "RTL8192CU" else if (board == 1) "RTL8188RU" else "RTL8188CUS"
    }
    override fun fits(condition: IntArray): Boolean {
        val me = if (big) { if (board == 2) 0x08 else 0x10 } else when (board) { 1 -> 0x04; 2 -> 0x01; else -> 0x02 }
        return condition.any { it and me == me }
    }
    override val gainList get() = if (!big && board == 1) "agc-ru" else "agc"

    override fun powerOn() {
        waitFor("start") { r1(0x004) and 0x02 != 0 }
        w1(0x01C, 0)
        w1(0x011, 0x2B)
        val core = r1(0x021)
        if (core and 1 == 0) { w1(0x021, core or 1); pause(1); set1(0x000, 0x01, 0) }
        set1(0x005, 0, 0x01)
        waitFor("start") { r2(0x004) and 0x100 == 0 }
        w2(0x004, 0x0812)
        set1(0x001, 0x02, 0)
        set1(0x600, 0x40, 0)
        waitFor("start", 1000) { r1(0x600) and 0x80 == 0 }
        set2(0x100, 0, 0x043F)
        w1(0xFE10, 0x19)
    }
    override fun interrupts() { w4(0x124, -1); w4(0x120, -1) }
    override fun receiveBundles() {
        set1(0x10C, 0, 0x04); set1(0xFE55, 0, 0x08)
        w1(0x280, 48); w1(0xFE5B, 4); w1(0xFE5D, 8); w1(0xFE5C, 6)
    }
    override fun groups() { w4(0x458, 0x99997631.toInt()); w1(0x51A, 0x16); w2(0x4CA, 0x0708) }
    override fun baseband() {
        set2(0x002, 0, 0x2003); w2(0x028, 0xDB83); w1(0x01F, 0x07); w1(0x002, 0x17)
        w1(0x022, 0x0F); w1(0x015, 0xE9); w1(0x025, 0x80)
        loadBaseband()
        if (oneSender) {
            set4(0x804, 0x03, 0x02); set4(0x90C, 0x300033, 0x200022); set4(0xA04, 0xFF000000.toInt(), 0x45000000); set4(0xC04, 0xFF, 0x23); set4(0xC70, 0x30, 0x10)
            for (r in intArrayOf(0xE74, 0xE78, 0xE7C, 0xE80, 0xE88)) set4(r, 0x0C000000, 0x08000000)
        }
        loadGain()
        strongCck = r4(0x824) and 0x200 != 0
    }
    override fun readRadio(chain: Int, reg: Int) = oldRead(chain, reg)
    override fun writeRadio(chain: Int, reg: Int, v: Int) = w4(0x840 + chain * 4, (reg and 0x3F shl 20) or (v and 0xFFFFF))
    override fun radios() {
        oldRadios(radio)
        if (early) { writeRadio(0, 0x1A, 0x30255); writeRadio(0, 0x1B, 0x50A00) }
        set4(0x800, 0, 0x01000000); set4(0x800, 0, 0x02000000)
    }
    override fun change(channel: Int, first: Boolean) {
        for (c in 0 until chains) writeRadio(c, 0x18, radio[c] and 0x3FF.inv() or channel)
        set1(0x603, 0, 0x04)
        set4(0x800, 1, 0); set4(0x900, 1, 0); set4(0x884, 0, 0x400)
        writeRadio(0, 0x18, radio[0] and 0xFFF.inv() or channel or 0x400)
    }
    override fun antenna() {
        if (big) return
        set1(0x04E, 0, 0x80); set4(0x878, 0, 0x2000); set1(0x04E, 0x80, 0)
    }
    override fun finish() {
        settleOscillator()
        w1(0xFE40, 0xE0); w1(0xFE41, 0x8D); w1(0xFE42, 0x80)
        for (c in 0 until chains) if (amplifier and (1 shl c) == 0) for (v in intArrayOf(0x0F406, 0x4F406, 0x8F406, 0xCF406)) writeRadio(c, 0x15, v)
        if (amplifier and 0x10 == 0) set1(0x016, 0xF0, 0x90)
        w1(0x015, 0xE9)
    }
    override fun powerOff() {
        w1(0x522, 0xFF)
        writeRadio(0, 0, 0)
        w1(0x600, 0x40); w1(0x002, 0x16); w1(0x002, 0x14)
        w1(0x003, 0x54); w1(0x080, 0)
        w2(0x008, 0x70A3); w1(0x028, 0x80); w2(0x024, 0x880F); w1(0x000, 0xF9)
        w2(0x046, 0)
        r4(0x044).let { v -> val kept = v and 0xFF00.inv(); w4(0x044, kept or (kept shl 8 and 0xFF00) or 0x00FF0000) }
        w1(0x043, 0)
        r2(0x042).let { v -> val kept = v and 0xF0.inv(); w2(0x042, kept or (kept and 0x0F shl 4) or 0x0780) }
        w2(0x04C, 0x8080); w2(0x008, 0x70A3); w1(0x001, 0x82)
        w1(0x020, 0x04); set1(0x021, 0x01, 0); w1(0x011, 0x23)
        w2(0x004, 0x4802); w1(0x01C, 0x0E)
    }

    override fun isReport(b: ByteArray, at: Int) = false
    override fun strength(b: ByteArray, at: Int, old: Boolean): Int {
        if (!old) return (b[at + 4].toInt() ushr 1 and 0x7F) - 110
        val r = b[at + 5].toInt() and 0xFF
        return if (strongCck) OLD[r ushr 5 and 3] - (r and 0x1F shl 1) else OLD[r ushr 6] - (r and 0x3E)
    }
    private companion object { val OLD = intArrayOf(16, -12, -26, -46) }
}

/** RTL8188EUS and RTL8188ETV: TP-Link TL-WN722N v2 and v3, TL-WN725N v2 and many others. 2.4 GHz only. */
class Rtl8188eu(usb: UsbPipe, outPipes: Int) : Realtek(usb, outPipes) {
    override val name = "RTL8188EUS"
    override val channels = LOW
    override val tables by lazy { ChipTables.load("rtl8188eu") }
    override val bundle = 6
    override val step = 128
    override val rateMask = 0x3F
    private var board = 0; private var crystal = 0x20
    private val radio = IntArray(1)

    init { pages = 169; publicPages = 142; receiveBuffer = 0x2400; romLimit = 256 }

    override fun identify(config: Int) {}
    override fun useRom(rom: IntArray) = with(rom) { crystal = or(0xB9, 0x20) and 0x3F; board = or(0xC1, 0) ushr 5 }
    override fun fits(condition: IntArray): Boolean { val me = when (board) { 1 -> 0x04; 2 -> 0x01; else -> 0x02 }; return condition.any { it and me == me } }
    override fun pageLinks() = simplePageLinks(177)

    override fun powerOn() {
        waitFor("start") { r4(0x004) and 0x20000 != 0 }
        set1(0x002, 0x03, 0); set1(0x026, 0, 0x80)
        set1(0x005, 0x80, 0); set1(0x005, 0x18, 0); set1(0x005, 0, 0x01)
        waitFor("start") { r2(0x004) and 0x100 == 0 }
        set1(0x023, 0x10, 0)
        w2(0x100, 0); set2(0x100, 0, 0x043F)
    }
    override fun interrupts() { w4(0x0B4, -1); w4(0x0B0, 0x24000300); w4(0x0B8, 0x0F00); set1(0xFE55, 0, 0x10) }
    override fun receiveBundles() { set1(0x10C, 0, 0x04); w1(0x280, 48); w1(0x281, 4) }
    override fun baseband() {
        set2(0x002, 0, 0x2003); w1(0x01F, 0x07); w1(0x002, 0x17)
        loadBaseband(); loadGain()
        strongCck = r4(0x824) and 0x200 != 0
        w4(0xC50, 0x69553422); w4(0xC50, 0x69553420)
        w4(0x024, r4(0x024) and 0x007FF800.inv() or (crystal or (crystal shl 6) shl 11))
    }
    override fun readRadio(chain: Int, reg: Int) = oldRead(chain, reg)
    override fun writeRadio(chain: Int, reg: Int, v: Int) = w4(0x840 + chain * 4, (reg shl 20) or (v and 0xFFFFF))
    override fun radios() { oldRadios(radio); set4(0x800, 0, 0x01000000); set4(0x800, 0, 0x02000000) }
    override fun change(channel: Int, first: Boolean) {
        writeRadio(0, 0x18, radio[0] and 0x3FF.inv() or channel)
        set1(0x603, 0, 0x04); set4(0x800, 1, 0); set4(0x900, 1, 0)
        writeRadio(0, 0x18, radio[0] and 0xFFF.inv() or channel or 0xC00)
    }
    override fun finish() {
        set1(0x4EC, 0, 0x01)
        w4(0x484, -1); w4(0x488, -1)
        settleOscillator()
        w1(0xFE58, 0)
    }
    override fun powerOff() {
        set1(0x4EC, 0x03, 0)
        w1(0x100, 0); w1(0x522, 0xFF)
        waitFor("stop", 10) { r4(0x5F8) == 0 || run { pause(5); false } }
        set1(0x002, 0x01, 0)
        w1(0x100, 0x3F); set1(0x101, 0x02, 0); set1(0x553, 0, 0x20)
        w1(0x080, 0); set1(0x194, 0x01, 0)
        w1(0x01F, 0); set1(0x023, 0, 0x10); set1(0x005, 0, 0x02)
        waitFor("stop", 10) { r2(0x004) and 0x200 == 0 || run { pause(5); false } }
        set1(0x026, 0, 0x80); set1(0x005, 0x10, 0x08); w1(0x007, 0)
        set1(0x041, 0x10, 0); set1(0xFE10, 0, 0x10)
        r1(0x01D).let { w1(0x01D, it and 0x08.inv()); w1(0x01D, it or 0x08) }
        w1(0x045, r1(0x044)); w1(0x046, 0xFF)
        w1(0x042, r1(0x042) shl 4); set1(0x047, 0, 0x0F)
        w4(0x064, 0x00080808)
    }

    override fun isReport(b: ByteArray, at: Int) = le(b, at + 12) ushr 14 and 3 != 0
    override fun strength(b: ByteArray, at: Int, old: Boolean) = newStrength(b, at, old)
}

/** RTL8192EU: TP-Link TL-WN823N v2, TL-WN822N v4, D-Link DWA-131 E1. 2.4 GHz only. */
class Rtl8192eu(usb: UsbPipe, outPipes: Int) : Realtek(usb, outPipes) {
    override val name = "RTL8192EU"
    override val channels = LOW
    override val tables by lazy { ChipTables.load("rtl8192eu") }
    override val bundle = 3
    override val step = 8
    private var crystal = 0x20
    private val radio = IntArray(2)

    init { chains = 2; pages = 243; publicPages = 222; receiveBuffer = 0x3D00 }

    override fun identify(config: Int) { bluetooth = config and 0x01000000 != 0 }
    private var bluetooth = false
    override fun useRom(rom: IntArray) = with(rom) { crystal = or(0xB9, 0x20) and 0x3F }
    override fun fits(condition: IntArray) = condition.any { it and 0x02 != 0 }
    override fun pageLinks() { set4(0x224, 0, 0x10000); waitFor("set up its memory", 1000) { r4(0x224) and 0x10000 == 0 } }
    override fun pageSize() {}

    override fun powerOn() {
        if (r4(0x0F0) and 0x01000000 != 0) w1(0x07C, 0xC3) else { set4(0x014, 0x00100000, 0x00500000); w1(0x07C, 0x83) }
        set1(0x028, 0x04, 0); set4(0x078, 0x380, 0); set1(0x028, 0x40, 0); set4(0x078, 0x200000, 0)
        set1(0x005, 0x18, 0); set1(0x005, 0x9C, 0)
        waitFor("start") { r4(0x004) and 0x20000 != 0 }
        set1(0x006, 0, 0x01); set1(0x005, 0, 0x01)
        waitFor("start") { r2(0x004) and 0x100 == 0 }
        w2(0x100, 0); set2(0x100, 0, 0x043F)
    }
    override fun interrupts() { w4(0x0B0, 0); w4(0x0B8, 0) }
    override fun bundles() { super.bundles(); w1(0x228, bundle shl 1) }
    override fun receiveBundles() { set1(0x290, 0x20, 0x1E); w4(0x280, 0x2006); set1(0x10C, 0, 0x04) }
    override fun baseband() {
        set2(0x002, 0, 0x0014); set2(0x002, 0, 0x2003); w1(0x01F, 0x07)
        loadBaseband(); loadGain()
        strongCck = r4(0x824) and 0x200 != 0
        w4(0xC50, 0x00040022); w4(0xC50, 0x00040020)
        w4(0x02C, r4(0x02C) and 0x00FFF000.inv() or (crystal or (crystal shl 6) shl 12))
        w4(0x024, 0x000F81FB)
    }
    override fun readRadio(chain: Int, reg: Int): Int {
        w4(0x824 + chain * 8, r4(0x824 + chain * 8) and 0x7F800000.inv() and Int.MAX_VALUE or (reg shl 23))
        set4(0x824, Int.MIN_VALUE, 0); pause(1); set4(0x824, 0, Int.MIN_VALUE)
        return r4((if (r4(0x820 + chain * 8) and 0x100 != 0) 0x8B8 else 0x8A0) + chain * 4) and 0xFFFFF
    }
    override fun writeRadio(chain: Int, reg: Int, v: Int) {
        set4(0x818, 0x20000, 0)
        w4(0x840 + chain * 4, (reg shl 20) or (v and 0xFFFFF))
        set4(0x818, 0, 0x20000)
    }
    override fun radios() {
        oldRadios(radio)
        set4(0x800, 0, 0x01000000); set4(0x800, 0, 0x02000000)
    }
    override fun restoreRadioSwitch(chain: Int, type: Int) { val off = chain % 2 * 16; w4(0x870, r4(0x870) and ((0x10 shl off).inv() or (type shl off))) }
    override fun change(channel: Int, first: Boolean) {
        for (c in 0 until chains) writeRadio(c, 0x18, radio[0] and 0x3FF.inv() or channel)
        set2(0x668, 0x180, 0); w1(0x483, 0)
        set4(0x800, 1, 0); set4(0x900, 1, 0)
        for (c in 0 until chains) setRadio(c, 0x18, 0xC00, 0xC00)
        set4(0xCE4, 0xC0000000.toInt(), 0)
    }
    override fun finish() { set1(0x4C6, 0x08, 0); w1(0x03E, 0); w1(0xFE58, 0) }
    override fun powerOff() {
        w1(0x100, 0); w1(0x522, 0xFF)
        waitFor("stop", 200) { r4(0x5F8) == 0 }
        set1(0x002, 0x01, 0); set1(0x002, 0x02, 0)
        w1(0x100, 0x03); set1(0x101, 0x02, 0); set1(0x553, 0, 0x20)
        w1(0x080, 0); w1(0x01F, 0); set1(0x04E, 0x80, 0)
        set1(0x005, 0, 0x02)
        waitFor("stop", 200) { r2(0x004) and 0x200 == 0 }
        set1(0x005, 0x10, 0x08)
    }

    override fun isReport(b: ByteArray, at: Int) = le(b, at + 8) and 0x10000000 != 0
    override fun strength(b: ByteArray, at: Int, old: Boolean) = newStrength(b, at, old) + if (old) 10 else 0
}

/** What the RTL8812AU and RTL8821AU share: 2.4 and 5 GHz, and the way channels are set. */
abstract class DualBand(usb: UsbPipe, outPipes: Int) : Realtek(usb, outPipes) {
    override val channels = LOW + HIGH
    override val step = 8
    override val gainPort = 0x81C
    protected var pa2 = false; protected var pa5 = false; protected var lna2 = false; protected var lna5 = false
    protected var crystal = 0x20
    private var swing2 = 0; private var swing5 = 0
    private var high: Boolean? = null

    init { receiveBuffer = 0x3E80; answerTime = 0x80; filter = 0x06200000; publicPages = 219 }

    override fun useRom(rom: IntArray) = with(rom) { crystal = or(0xB9, 0x20) and 0x3F; swing2 = or(0xC6, 0); swing5 = or(0xC7, 0) }
    override fun pageLinks() = simplePageLinks(255)
    override fun interrupts() { w4(0x0B0, 0); w4(0x0B8, 0) }
    override fun timing() { super.timing(); w1(0x55C, 0x50); w1(0x638, 0x50) }
    protected open val bundleLimit = 0x1001
    override fun receiveBundles() { w2(0x280, bundleLimit); set1(0x10C, 0, 0x04) }
    protected abstract val groupTime: Int
    protected abstract val groupSize: Int
    protected abstract fun burst()
    protected abstract fun retries()
    override fun groups() {
        w1(0xF050, 0x01); w2(0x288, 0x7400); w1(0x289, 0xF5)
        w1(0x456, groupTime); w4(0x458, groupSize or Int.MIN_VALUE)
        w1(0x55C, 0x50); w1(0x638, 0x50)
        burst()
        set1(0x4C7, 0, 0x80); w1(0x60C, 0x18); w1(0x512, 0); w2(0x4CA, 0x1F1F)
        retries()
        set1(0x01C, 0, 0x60)
        w4(0x444, 0x10); w4(0x448, 0xFFFFF000.toInt()); w4(0x44C, 0x10); w4(0x450, 0x003FF000)
        w4(0x48C, 0x15); w4(0x490, 0x003FF000); w4(0x494, 0x15); w4(0x498, 0xFFCFF000.toInt())
    }
    protected fun burstUsb2() = set1(0x290, 0x30, 0x0E or if (r1(0xFE17) and 0x30 == 0) 0x10 else 0x20)
    protected abstract fun setCrystal()
    override fun baseband() {
        set1(0x002, 0, 0x04); set1(0x002, 0, 0x03)
        w1(0x01F, 0x07); w1(0x076, 0x07)
        loadBaseband(); loadGain()
        for (c in 0 until chains) { w4(0xC50 + c * 0x200, 0x22); w4(0xC50 + c * 0x200, 0x20) }
        setCrystal()
        strongCck = r4(0x804) and 0x10000 != 0
    }
    override fun radios() { for (c in 0 until chains) loadRadio(c) }
    override fun readRadio(chain: Int, reg: Int): Int {
        val port = if (r4(0xC00 + chain * 0x200) and 0x04 != 0) 0xD04 else 0xD08
        set4(0x8B0, 0xFF, reg)
        return r4(port + chain * 0x40) and 0xFFFFF
    }
    override fun writeRadio(chain: Int, reg: Int, v: Int) = w4(0xC90 + chain * 0x200, (reg shl 20) or (v and 0xFFFFF))
    override fun antenna() { w1(0x04E, 0x82); set4(0x878, 0, 0x2000) }
    override fun finish() { set1(0x4C6, 0x08, 0); w1(0x2BF, 0x01); w1(0x070, 0); w1(0x03E, 0); w1(0xFE58, 0) }

    protected abstract fun lowBand()
    protected abstract fun highBand()
    protected open fun avoidHum(channel: Int) {}
    protected fun quietSending() { for (i in 0 until 100) if (r2(0x41A) and 0x30 == 0x30) return }

    override fun change(channel: Int, first: Boolean) {
        val up = channel > 14
        if (first || up != high) {
            if (up) highBand() else lowBand()
            val swing = if (up) swing5 else swing2
            for (c in 0..1) set4(0xC1C + c * 0x200, 0xFFE00000.toInt(), SWING[swing shr (c * 2) and 3] shl 21)
            high = up
        }
        set4(0x860, 0x1FFE0000, when (channel) { in 36..48 -> 0x09280000; in 50..64 -> 0x08A60000; in 100..116 -> 0x08A40000; in 118..999 -> 0x08240000; else -> 0x12D40000 })
        for (c in 0 until chains) {
            setRadio(c, 0x18, 0x70300, when (channel) { in 36..64 -> 0x10100; in 100..140 -> 0x30100; in 141..999 -> 0x50100; else -> 0 })
            avoidHum(channel)
            setRadio(c, 0x18, 0xFF, channel)
        }
        set2(0x668, 0x180, 0); w1(0x483, 0)
        set4(0x8AC, 0x003003C3, 0x00300200); set4(0x8C4, 0x40000000, 0)
        set4(0x848, 0x03C00000, if (chains == 2) 0x01C00000 else 0x02000000)
        avoidHum(channel)
        for (c in 0 until chains) setRadio(c, 0x18, 0xC00, 0xC00)
    }

    override fun isReport(b: ByteArray, at: Int) = le(b, at + 8) and 0x10000000 != 0
    private companion object { val SWING = intArrayOf(0x200, 0x16A, 0x101, 0x0B6) }
}

/** RTL8812AU: Alfa AWUS036ACH, TP-Link Archer T4U and other two-antenna dual-band adapters. */
class Rtl8812au(usb: UsbPipe, outPipes: Int, private val fast: Boolean) : DualBand(usb, outPipes) {
    override val name = "RTL8812AU"
    override val tables by lazy { ChipTables.load("rtl8812au") }
    override val bundle = 1
    override val groupTime = 0x70
    override val groupSize = 0x1FFFF
    override val bundleLimit get() = if (fast) 0x1A07 else 0x1001
    private var later = false; private var front = 0
    private var masks = IntArray(0)

    init { chains = 2; pages = 248 }

    override fun identify(config: Int) { later = config ushr 12 and 15 == 1 }
    override fun useRom(rom: IntArray) = with(rom) {
        super.useRom(this)
        val pa = or(0xBC, 0); val l2 = or(0xBD, 0); val l5 = or(0xBF, 0)
        pa2 = pa and 0x30 == 0x30; pa5 = pa and 0x03 == 0x03; lna2 = l2 and 0x08 != 0; lna5 = l5 and 0x08 != 0
        fun amp(v: Int) = (v shr 2 and 1) or (v shr 6 and 1 shl 2)
        fun ear(v: Int) = (v and 3) or (v shr 4 and 3 shl 2)
        masks = listOfNotNull(if (pa2) 0x01 or (amp(l2) shl 4) else null, if (pa5) 0x02 or (amp(l5) shl 4) else null,
            if (lna2) 0x04 or (ear(l2) shl 4) else null, if (lna5) 0x08 or (ear(l5) shl 4) else null).map { it and 0xFF }.toIntArray()
        val o = rom[0xCA]
        front = if (o and 0x80 != 0) { if (!lna5) 4 else if (!pa5) 2 else if (pa2 && lna2) 3 else 0 }
            else (o and 0x3F).let { if (it == 4 && pa2 && lna2 && pa5 && lna5) 0 else it }
    }
    override fun fits(condition: IntArray) = condition.any { c -> c != 0 && masks.any { c and it == it } }
    override val macList get() = if (pa2 || pa5 || lna2 || lna5) "mac" else "mac-plain"
    override fun pageSize() = set1(0x104, 0xF0, 0x30)

    override fun powerOn() {
        w1(0x01F, 0x05); w1(0x01F, 0x07); w1(0x076, 0x05); w1(0x076, 0x07)
        set1(0x012, 0, 0x01); set2(0x014, 0x0180, 0); set1(0x023, 0x10, 0)
        w1(0x046, 0); w1(0x043, 0)
        set1(0x005, 0x08, 0); set1(0x003, 0, 0x04); set1(0x005, 0x04, 0)
        waitFor("start") { r4(0x004) and 0x20000 != 0 }
        set1(0x005, 0x08, 0); set1(0x005, 0, 0x01)
        waitFor("start") { r2(0x004) and 0x100 == 0 }
        w2(0x100, 0); set2(0x100, 0, 0x043F)
    }
    override fun burst() {
        if (r1(0x0FF) and 0x80 != 0) burstUsb2() else { set1(0x290, 0x30, 0x0E); set1(0xF008, 0x18, 0) }
    }
    override fun retries() = set1(0x420, 0x80, 0)
    override fun setCrystal() = w4(0x02C, r4(0x02C) and 0x7FF80000.inv() or (crystal or (crystal shl 6) shl 19))
    override fun readRadio(chain: Int, reg: Int): Int {
        if (later) return super.readRadio(chain, reg)
        if (reg != 0) set4(0x838, 0, 0x08)
        val v = super.readRadio(chain, reg)
        if (reg != 0) set4(0x838, 0x08, 0)
        return v
    }

    private fun pins(a: Int, b: Int = a) { w4(0xCB0, a); w4(0xEB0, b) }
    private fun flip(v: Int) { set4(0xCB4, 0x3FF00000, v); set4(0xEB4, 0x3FF00000, v) }
    override fun lowBand() {
        set4(0x808, 0, 0x30000000); set4(0x834, 0x02, 0x01); set4(0x830, 0x3E000, 0x2E000); set4(0x82C, 0x03, 0)
        when (front) {
            0, 1, 2 -> { pins(0x77777777); flip(0) }
            3 -> { pins(0x54337770); flip(0x01000000); set4(0x900, 0x0303, 0x01) }
            4 -> { pins(0x77777777); flip(0x00100000) }
            5 -> { w1(0xCB2, 0x77); w4(0xEB0, 0x77777777); set1(0xCB7, 0x01, 0); set4(0xEB4, 0x3FF00000, 0) }
        }
        set4(0x80C, 0xF0, 0x10); set4(0xA04, 0x0F000000, 0x01000000)
        set4(0x440, 0xFFFFF, 0x0F)
        w1(0x454, 0)
    }
    override fun highBand() {
        w1(0x454, 0x80); quietSending()
        set4(0x808, 0x10000000, 0x20000000); set4(0x834, 0x01, 0x02); set4(0x830, 0x3E000, 0x2A000); set4(0x82C, 0x03, 0x01)
        when (front) {
            0 -> { pins(0x77337717); flip(0x01000000) }
            1 -> { pins(0x77337717); flip(0) }
            2, 4 -> { pins(0x77337777); flip(0x01000000) }
            3 -> { pins(0x54337717); flip(0x01000000); set4(0x900, 0x0303, 0x01) }
            5 -> { w1(0xCB2, 0x33); w4(0xEB0, 0x77337777); set1(0xCB7, 0, 0x01); set4(0xEB4, 0x3FF00000, 0x01000000) }
        }
        set4(0x80C, 0xF0, 0); set4(0xA04, 0, 0x0F000000)
        set4(0x440, 0xFFFFF, 0x150)
    }
    /** The chip's own clock hums near the top of the 2.4 GHz band. Moving the clock moves the hum. */
    override fun avoidHum(channel: Int) {
        val top = channel == 13 || channel == 14
        if (later) { set4(0x8AC, 0x400, 0x800); if (top) { set4(0x8AC, 0, 0x300); set4(0x8C4, 0, 0x40000000) } }
        else if (top) set4(0x8AC, 0, 0x300) else if (channel < 14) set4(0x8AC, 0x100, 0x200)
    }
    override fun strength(b: ByteArray, at: Int, old: Boolean) = newStrength(b, at, old)

    override fun powerOff() {
        w1(0x100, 0); w1(0x522, 0xFF)
        waitFor("stop", 10) { r4(0x5F8) == 0 || run { pause(5); false } }
        w1(0xC00, 0x04); w1(0xE00, 0x04)
        set1(0x002, 0x01, 0); set1(0x002, 0x02, 0)
        w1(0x100, 0x03); set1(0x101, 0x02, 0); set1(0x553, 0, 0x20)
        set1(0x003, 0x04, 0); w1(0x080, 0)
        w1(0xC00, 0x04); w1(0xE00, 0x04); set1(0x002, 0x02, 0)
        set1(0x007, 0xFF, 0x28); set1(0x008, 0x02, 0); set1(0x005, 0, 0x02)
        waitFor("stop", 10) { r2(0x004) and 0x200 == 0 || run { pause(5); false } }
        set1(0x003, 0x04, 0); w1(0x080, 0x05)
        set1(0x042, 0xF0, 0xC0); w1(0x043, 0x07); w1(0x045, 0); w1(0x046, 0xFF); w1(0x047, 0)
        set2(0x014, 0, 0x0180); set1(0x012, 0x01, 0); set1(0x023, 0, 0x10); set1(0x008, 0x02, 0); set1(0x007, 0xFF, 0x20)
        set1(0x01F, 0x02, 0); set1(0x076, 0x02, 0); set1(0x005, 0, 0x08)
    }
}

/** RTL8811AU and RTL8821AU: Alfa AWUS036ACS, TP-Link Archer T2U and other small dual-band adapters. */
class Rtl8821au(usb: UsbPipe, outPipes: Int) : DualBand(usb, outPipes) {
    override val name = "RTL8811AU"
    override val tables by lazy { ChipTables.load("rtl8821au") }
    override val bundle = 6
    override val groupTime = 0x5E
    override val groupSize = 0xFFFF
    private var bluetooth = false

    init { chains = 1; pages = 243 }

    override fun identify(config: Int) {}
    override fun useRom(rom: IntArray) = with(rom) {
        super.useRom(this)
        val pa = or(0xBC, 0)
        pa2 = pa and 0x10 != 0; pa5 = pa and 0x01 != 0; lna2 = or(0xBD, 0) and 0x08 != 0; lna5 = or(0xBF, 0) and 0x08 != 0
        bluetooth = r4(0x068) and 0x00100000 != 0
    }
    override fun fits(condition: IntArray): Boolean {
        val me = if (!pa2 && !lna2 && !pa5 && !lna5 && !bluetooth) 0x04 else (if (pa5) 1 else 0) or (if (lna5) 2 else 0) or (if (bluetooth) 8 else 0)
        return me != 0 && condition.any { it == me }
    }
    override fun morePages() { w1(0x457, SPARE); w1(0x229, SPARE); set1(0x22A, 0, 0x02) }
    override fun pageSize() {}

    override fun powerOn() {
        set1(0x005, 0x88, 0); set1(0x04A, 0x01, 0); set1(0x005, 0x18, 0)
        set1(0x020, 0, 0x01); set1(0x067, 0x10, 0); pause(1); set1(0x000, 0x20, 0)
        set1(0x005, 0x1C, 0)
        waitFor("start") { r4(0x004) and 0x20000 != 0 }
        set1(0x006, 0, 0x01); set1(0x005, 0x80, 0); set1(0x005, 0x18, 0); set1(0x005, 0, 0x01)
        waitFor("start") { r2(0x004) and 0x100 == 0 }
        set1(0x04F, 0, 0x01); set1(0x067, 0, 0x30); set1(0x025, 0x40, 0)
        set1(0x049, 0, 0x02); set1(0x063, 0, 0x02); set1(0x062, 0x02, 0); set1(0x058, 0, 0x01); set1(0x05A, 0, 0x02)
        set1(0x02E, 0xFF, 0x82); set1(0x010, 0, 0x40)
        w2(0x100, 0); set2(0x100, 0, 0x043F)
        if (r4(0x0F0) and 0x01000000 != 0) set1(0x07C, 0, 0x40)
    }
    override fun bundles() { super.bundles(); w1(0x228, bundle shl 1) }
    override fun burst() = burstUsb2()
    override fun retries() { w1(0x420, 0x80); w4(0x460, 0x03087777) }
    override fun setCrystal() = w4(0x02C, r4(0x02C) and 0x00FFF000.inv() or (crystal or (crystal shl 6) shl 12))

    private fun skipBooster() { set4(0xCB4, 0x00100000, 0); set4(0xCB4, 0x00400000, 0); set4(0xCB0, 0, 0x07); set4(0xCB0, 0, 0x0700) }
    override fun lowBand() {
        set4(0x808, 0, 0x30000000)
        set4(0xCB0, 0xF000, 0x7000); set4(0xCB0, 0xF0, 0x70)
        if (lna2) { set4(0xCB4, 0, 0x00100000); set4(0xCB4, 0x00400000, 0); set4(0xCB0, 0x05, 0x02); set4(0xCB0, 0x0500, 0x0200) } else skipBooster()
        set4(0xC1C, 0x0F00, 0)
        set4(0x80C, 0xF0, 0x10); set4(0xA04, 0x0F000000, 0x01000000)
        set4(0x440, 0xFFFFF, 0x0F)
        w1(0x454, 0)
    }
    override fun highBand() {
        set4(0xCB0, 0xF000, 0x5000); set4(0xCB0, 0xF0, 0x40)
        if (lna2) skipBooster()
        w1(0x454, 0x80); quietSending()
        set4(0x808, 0x10000000, 0x20000000)
        set4(0xC1C, 0x0F00, 0x0100)
        set4(0x80C, 0xF0, 0); set4(0xA04, 0, 0x0F000000)
        set4(0x440, 0xFFFFF, 0x150)
    }
    override fun strength(b: ByteArray, at: Int, old: Boolean): Int {
        if (!old) return newStrength(b, at, false)
        val r = b[at + 5].toInt() and 0xFF
        return -6 - 2 * (r and 0x1F) + when (r ushr 5) { 5 -> -32; 4 -> -24; 2 -> -11; 1 -> 5; 0 -> 21; else -> 0 }
    }

    override fun powerOff() {
        w1(0x100, 0); w1(0x522, 0xFF)
        waitFor("stop", 10) { r4(0x5F8) == 0 || run { pause(5); false } }
        set1(0x002, 0x01, 0); set1(0x002, 0x02, 0)
        w1(0x100, 0x03); set1(0x101, 0x02, 0); set1(0x553, 0, 0x20)
        set1(0x003, 0x04, 0); w1(0x080, 0)
        w1(0x01F, 0); set1(0x04F, 0x01, 0); set1(0x049, 0x02, 0); set1(0x006, 0, 0x01); set1(0x005, 0, 0x02)
        waitFor("stop", 10) { r2(0x004) and 0x200 == 0 || run { pause(5); false } }
        set1(0x000, 0, 0x20); set1(0x020, 0x01, 0); set1(0x005, 0x10, 0x08); set1(0x04A, 0, 0x01)
    }
    private companion object { const val SPARE = 252 }
}
