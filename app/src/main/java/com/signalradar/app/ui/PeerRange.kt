package com.signalradar.app.ui

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.uwb.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.security.SecureRandom
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal fun parseHex(s: String): ByteArray {
    require(s.length in listOf(4, 16, 32) && s.all { it.digitToIntOrNull(16) != null })
    return s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

private fun ByteArray.asHex() = joinToString("") { "%02X".format(it) }

internal data class PairInfo(val address: String, val channel: Int, val preamble: Int, val session: Int, val secret: String) {
    fun encode() = listOf(address, channel, preamble, session, secret).joinToString("-")
}

internal fun parseOffer(code: String): PairInfo {
    val parts = code.trim().split("-")
    require(parts.size == 5 && parts[0].length in listOf(4,16) && parts[4].length == 32)
    parseHex(parts[0])
    parseHex(parts[4])
    return PairInfo(parts[0], parts[1].toInt().also { require(it in 1..15) },
        parts[2].toInt().also { require(it in 1..32) }, parts[3].toInt().also { require(it > 0) }, parts[4])
}

@Composable
fun PeerTool() {
    val ctx = LocalContext.current
    val supported = remember { ctx.packageManager.hasSystemFeature("android.hardware.uwb") && android.os.Build.VERSION.SDK_INT >= 34 }
    var open by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        denied = !it
        open = it
    }
    Column(Modifier.padding(16.dp)) {
        Text("Ultra-wideband", color = Palette.green)
        Text(if (supported) "Measure distance between two cooperating phones running Signal Radar. Enable UWB on both."
             else "Secure ranging requires two UWB phones with Android 14 or newer.", fontSize = 13.sp)
        if (supported) OutlinedButton(onClick = {
            if (ctx.checkSelfPermission("android.permission.UWB_RANGING") == PackageManager.PERMISSION_GRANTED) open = true
            else permission.launch("android.permission.UWB_RANGING")
        }) { Text("Pair phones") }
        if (denied) Text("Nearby devices permission is needed for ranging.", color = Palette.amber)
    }
    if (open) PeerDialog { open = false }
}

@Composable
private fun PeerDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    val life = LocalLifecycleOwner.current.lifecycle
    var host by remember { mutableStateOf<Boolean?>(null) }
    var input by remember { mutableStateOf("") }
    var local by remember { mutableStateOf("") }
    var offer by remember { mutableStateOf<PairInfo?>(null) }
    var session by remember { mutableStateOf<UwbClientSessionScope?>(null) }
    var start by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var done by remember { mutableStateOf(false) }
    DisposableEffect(life) {
        val listener = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) close()
        }
        life.addObserver(listener)
        onDispose { life.removeObserver(listener) }
    }
    LaunchedEffect(host) {
        val controller = host ?: return@LaunchedEffect
        status = "Opening UWB…"
        try {
            val manager = UwbManager.createInstance(ctx.applicationContext)
            val scope = if (controller) manager.controllerSessionScope() else manager.controleeSessionScope()
            local = scope.localAddress.address.asHex()
            if (scope is UwbControllerSessionScope) {
                val random = SecureRandom()
                offer = PairInfo(local, scope.uwbComplexChannel.channel, scope.uwbComplexChannel.preambleIndex,
                    random.nextInt(Int.MAX_VALUE - 1) + 1, ByteArray(16).also { random.nextBytes(it) }.asHex())
            }
            session = scope
            status = "Share these details privately in person. They expire when you close this screen."
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = "Check UWB availability, permissions and controller support."; done = true }
    }
    LaunchedEffect(start) {
        if (!start) return@LaunchedEffect
        val scope = session ?: return@LaunchedEffect
        val info = offer ?: parseOffer(input)
        val peer = if (host == true) input.trim() else info.address
        status = "Waiting for peer…"
        try {
            val params = RangingParameters(
                uwbConfigType = RangingParameters.CONFIG_PROVISIONED_UNICAST_DS_TWR,
                sessionId = info.session, subSessionId = 0, sessionKeyInfo = parseHex(info.secret),
                subSessionKeyInfo = null, complexChannel = UwbComplexChannel(info.channel, info.preamble),
                peerDevices = listOf(UwbDevice.createForAddress(parseHex(peer))),
                updateRateType = RangingParameters.RANGING_UPDATE_RATE_AUTOMATIC)
            withTimeout(120000L) {
                scope.prepareSession(params).takeWhile { it !is RangingResult.RangingResultPeerDisconnected }.collectLatest { event ->
                    if (event is RangingResult.RangingResultPosition) {
                        val meters = event.position.distance?.value
                        status = if (meters != null && meters.isFinite() && meters >= 0f) "%.2f m".format(meters) else "Waiting for distance…"
                        delay(3000L)
                        status = "No fresh distance"
                    }
                }
            }
            status = "Peer disconnected."
        } catch (e: TimeoutCancellationException) { status = "Session timed out." }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = "Could not range. Both phones need provisioned UWB support and matching codes." }
        finally { done = true }
    }
    AlertDialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("UWB distance") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (host == null) {
                    Text("Choose Host on one phone and Join on the other. Enter the host code on the joining phone and its address on the host. Start Join first.")
                    Row {
                        TextButton(onClick = { host = true }) { Text("Host") }
                        TextButton(onClick = { host = false }) { Text("Join") }
                    }
                } else if (session != null && !start && !done) {
                    Text(if (host == true) "Host code" else "Joining address")
                    Text(offer?.encode() ?: local, color = Palette.green, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    OutlinedTextField(input, { input = it.trim().take(80) },
                        label = { Text(if (host == true) "Joining address" else "Host code") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
                Text(status, fontSize = if (start) 20.sp else 13.sp)
            }
        }, confirmButton = {
            if (session != null && !start && !done) TextButton(onClick = {
                val ok = runCatching {
                    if (host == true) {
                        require(input.length == 4 || input.length == 16)
                        parseHex(input)
                    } else parseOffer(input)
                }.isSuccess
                if (ok) start = true else status = "Check the code and try again."
            }) { Text("Start") }
        }, dismissButton = { TextButton(onClick = close) { Text(if (start) "Stop" else "Close") } })
}
