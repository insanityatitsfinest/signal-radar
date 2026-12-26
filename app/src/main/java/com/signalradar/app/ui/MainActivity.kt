package com.signalradar.app.ui

import com.signalradar.app.net.AlprTracker
import com.signalradar.app.net.Prefs
import com.signalradar.app.edition.Edition
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.signalradar.app.scan.Confidence
import com.signalradar.app.scan.Heading
import com.signalradar.app.scan.ScanEngine
import com.signalradar.app.scan.Source
import com.signalradar.app.sdr.HackRfRadio
import com.signalradar.app.wifi.WifiRadio
import kotlinx.coroutines.delay
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val perms: Array<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }.toTypedArray()

    private var granted by mutableStateOf(false)
    private var started = false
    private var ready by mutableStateOf(false)
    private var loadError by mutableStateOf(false)
    private var limited by mutableStateOf(false)

    private val launcher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh()
        limited = true
        if (started) ScanEngine.stop()
        startScanning()
    }

    private fun refresh() {
        granted = perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun startScanning() {
        started = true
        ScanEngine.start()
        if (AlprTracker.cams.value.isNotEmpty()) AlprTracker.startTracking(this)
        // Pull the ALPR camera map on open (fine-location granted) unless the user turned it off.
        // Only when we don't already have it, so returning from another app keeps the loaded list.
        if (Prefs.autoLoadAlpr(this) &&
            AlprTracker.cams.value.isEmpty() && !AlprTracker.loading.value &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
            AlprTracker.load(this, Prefs.radius(this))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        HackRfRadio.init(this); WifiRadio.init(this)
        if (savedInstanceState == null) plugged(intent)
        lifecycleScope.launch {
            try {
                Prefs.prepare(applicationContext)
                ScanEngine.init(applicationContext)
                ready = true
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && (granted || limited) && !started) startScanning()
            } catch (e: java.io.IOException) { loadError = true }
        }
        refresh()
        setContent {
            AppTheme {
                if (loadError) Button(onClick = { recreate() }) { Text("Could not read settings. Retry") }
                else if (!ready) Text("Opening Signal Radar…", modifier = Modifier.padding(32.dp))
                else if (granted || limited) AppRoot(granted) { launcher.launch(perms) }
                else PermissionScreen({ launcher.launch(perms) }, { limited = true; startScanning() })
            }
        }
    }

    /** Android opens the app when a HackRF or a Wi-Fi adapter is plugged in, if the user picks it for that. */
    private fun plugged(i: Intent?) {
        if (i?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val d = androidx.core.content.IntentCompat.getParcelableExtra(i, UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
        if (d != null && WifiRadio.isAdapter(d)) WifiRadio.openedByPlug() else HackRfRadio.openedByPlug()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        plugged(intent)
    }

    override fun onStart() {
        super.onStart()
        HackRfRadio.resume(); WifiRadio.resume()
        refresh()
        ScanEngine.setBackground(false)
        Heading.start(this)
        if (ready && (granted || limited) && !started) startScanning()
    }

    override fun onStop() {
        super.onStop()
        Heading.stop()
        if (!isChangingConfigurations) { HackRfRadio.pause(); WifiRadio.pause() }
        AlprTracker.pause(this)
        if (Edition.scansInBackground()) ScanEngine.setBackground(true) else ScanEngine.stop()
        started = false
    }
}

@Composable
private fun PermissionScreen(onRequest: () -> Unit, onSkip: () -> Unit) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Signal Radar", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Palette.green)
        Spacer(Modifier.height(16.dp))
        Text(
            "To find Bluetooth and Wi-Fi devices around you, Android requires the Nearby devices and " +
                "Location permissions. The optional online map shares precise coordinates with external map servers. It starts off.",
            textAlign = TextAlign.Center, color = Palette.text,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onSkip) { Text("Continue with available features") }
        Button(onClick = onRequest) { Text("Grant permissions") }
        Spacer(Modifier.height(12.dp))
        Text(
            "If you denied them before, open Settings → Apps → Signal Radar → Permissions.",
            textAlign = TextAlign.Center, color = Palette.muted, fontSize = 12.sp,
        )
    }
}

private enum class Tab(val label: String) { RADAR("Radar"), DEVICES("Devices"), THREATS("Threats"), TOOLS("Tools"), HISTORY("History") }

@Composable
internal fun AppRoot(
    fullAccess: Boolean,
    radios: kotlinx.coroutines.flow.StateFlow<List<com.signalradar.app.scan.Device>> = ScanEngine.devicesFlow,
    request: () -> Unit,
) {
    val ctx = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var detailKey by rememberSaveable { mutableStateOf<String?>(null) }
    var lensOpen by rememberSaveable { mutableStateOf(false) }
    var explore by rememberSaveable { mutableStateOf<String?>(null) }
    var exploreName by rememberSaveable { mutableStateOf<String?>(null) }
    var gattOpen by rememberSaveable { mutableStateOf(false) }
    var serverOpen by rememberSaveable { mutableStateOf(false) }
    var extraOpen by rememberSaveable { mutableStateOf(false) }
    var hackRfOpen by rememberSaveable { mutableStateOf(false) }
    var adapterOpen by rememberSaveable { mutableStateOf(false) }
    // Plugging the HackRF or a Wi-Fi adapter in opens its screen, whatever was showing.
    val plugs by HackRfRadio.opened.collectAsState()
    var plugsSeen by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(plugs) { if (plugs > plugsSeen) { hackRfOpen = true; adapterOpen = false; detailKey = null; lensOpen = false; explore = null }; plugsSeen = plugs }
    val adapterPlugs by WifiRadio.opened.collectAsState()
    var adapterPlugsSeen by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(adapterPlugs) { if (adapterPlugs > adapterPlugsSeen) { adapterOpen = true; hackRfOpen = false; detailKey = null; lensOpen = false; explore = null }; adapterPlugsSeen = adapterPlugs }
    // Opening a device replaces the whole screen, and so does changing tabs. This keeps each tab's
    // filter, search text, sort order and scroll position until you come back to it.
    val screens = rememberSaveableStateHolder()
    val journal: com.signalradar.app.data.JournalModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val source by radios.collectAsState()
    val profile by journal.profile.collectAsState()
    val names by journal.names.collectAsState()
    val devices = remember(source, profile, names) {
        if (profile != names.first || names.second.isEmpty()) source
        else source.map { d -> names.second[d.key]?.let { label ->
            d.copy(name = label, details = listOf("Original name" to d.displayName) + d.details)
        } ?: d }
    }
    val status by ScanEngine.status.collectAsState()

    var locationOn by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            locationOn = ctx.getSystemService(LocationManager::class.java)?.isLocationEnabled ?: true
            delay(3000)
        }
    }

    LaunchedEffect(Unit) {
        ScanEngine.newThreat.collect { d ->
            vibrate(ctx, if (d.hasThreat(Confidence.HIGH)) 600L else 250L)
        }
    }

    BackHandler(enabled = (detailKey != null && explore == null && !hackRfOpen) || lensOpen) { // the GATT, HackRF and phone-as-device screens close themselves
        if (lensOpen) lensOpen = false else detailKey = null
    }

    if (lensOpen) {
        LensFinderScreen(onBack = { lensOpen = false })
        return
    }
    // What keeps scanning from working, shown wherever people wait for devices to turn up.
    val warnings: @Composable () -> Unit = {
        if (Prefs.failed.collectAsState().value) Text("Settings could not be saved. Check available storage.", color = Palette.amber)
        if (!fullAccess) InfoCard("Limited access", "Tap to enable missing Bluetooth or Wi-Fi permissions.", Palette.amber, onClick = request)
        val warn = when {
            !status.bluetoothOn -> "Bluetooth is off. Tap here to turn it on, then your Bluetooth devices show up." to Settings.ACTION_BLUETOOTH_SETTINGS
            !locationOn -> "Location is off. Android hides Wi-Fi and Bluetooth devices until it's on. Tap here to turn it on." to Settings.ACTION_LOCATION_SOURCE_SETTINGS
            status.message != null -> status.message!! to null
            else -> null
        }
        if (warn != null) InfoCard("Heads up", warn.first, Palette.amber, onClick = warn.second?.let { a ->
            { ctx.startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        })
    }

    // The explorer sits on top of whichever screen opened it, so Back returns there.
    val address = explore
    if (address != null) {
        val d = devices.filter { it.address == address }.let { l -> l.firstOrNull { it.source == Source.BLE } ?: l.firstOrNull() }
        GattExplorerScreen(address, d, exploreName) { explore = null }
        return
    }
    val dk = detailKey
    val signal = dk?.takeIf { it.startsWith(HackRfRadio.KEY) }?.removePrefix(HackRfRadio.KEY)?.toIntOrNull()
    if (hackRfOpen || signal != null) {
        screens.SaveableStateProvider("hackrf ${signal ?: ""}") { HackRfScreen(signal) { hackRfOpen = false; if (signal != null) detailKey = null } }
        return
    }
    LaunchedEffect(dk) { WifiRadio.follow(dk?.takeIf { it.startsWith(WifiRadio.KEY) }?.removePrefix(WifiRadio.KEY)) }
    if (dk != null) {
        screens.SaveableStateProvider("detail $dk") {
            DetailScreen(dk, devices, onExplore = { exploreName = null; explore = it }, onBack = { detailKey = null })
        }
        return
    }
    if (adapterOpen) {
        screens.SaveableStateProvider("adapter") { WifiAdapterScreen(open = { detailKey = WifiRadio.KEY + it }) { adapterOpen = false } }
        return
    }
    if (gattOpen) {
        screens.SaveableStateProvider("gatt") {
            GattPickerScreen(devices, warnings, onBack = { gattOpen = false }) { address, name -> exploreName = name; explore = address }
        }
        return
    }
    if (serverOpen) {
        PhoneServerScreen { serverOpen = false }
        return
    }

    if (extraOpen) {
        screens.SaveableStateProvider("extra") { Edition.Screen(devices, onBack = { extraOpen = false }) { detailKey = it } }
        return
    }

    val threatCount = devices.count { it.hasThreat(Confidence.MEDIUM) }
    Scaffold(
        containerColor = Palette.bg,
        bottomBar = {
            NavigationBar(containerColor = Palette.surface) {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = {
                            when (t) {
                                Tab.RADAR -> Icon(Icons.Default.LocationOn, null)
                                Tab.DEVICES -> Icon(Icons.AutoMirrored.Filled.List, null)
                                Tab.THREATS -> BadgedBox(badge = { if (threatCount > 0) Badge { Text("$threatCount") } }) {
                                    Icon(Icons.Default.Warning, null)
                                }
                                Tab.HISTORY -> Icon(Icons.Default.DateRange, null)
                                Tab.TOOLS -> Icon(Icons.Default.Build, null)
                            }
                        },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = Palette.greenDim),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                warnings()
                Box(Modifier.weight(1f)) {
                    val current = Tab.entries[tab]
                    screens.SaveableStateProvider(current.name) { when (current) {
                        Tab.HISTORY -> HistoryScreen(journal, devices)
                        Tab.RADAR -> RadarScreen(devices, onOpen = { detailKey = it }, openHistory = { tab = Tab.HISTORY.ordinal }, openGatt = { gattOpen = true }, openExtra = { extraOpen = true }, openHackRf = { hackRfOpen = true }, openAdapter = { adapterOpen = true })
                        Tab.DEVICES -> DevicesScreen(devices, openGatt = { gattOpen = true }, openHackRf = { hackRfOpen = true }, openAdapter = { adapterOpen = true }, onOpen = { detailKey = it })
                        Tab.THREATS -> ThreatsScreen(devices, onOpen = { detailKey = it })
                        Tab.TOOLS -> ToolsScreen(devices, onOpen = { detailKey = it }, onLens = { lensOpen = true }, onServer = { serverOpen = true }, openGatt = { gattOpen = true }, openExtra = { extraOpen = true }, openHackRf = { hackRfOpen = true }, openAdapter = { adapterOpen = true })
                    } }
                }
            }
        }
    }
}

private fun vibrate(ctx: Context, ms: Long) {
    try {
        val vm = ctx.getSystemService(VibratorManager::class.java) ?: return
        vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    } catch (_: Exception) {
    }
}
