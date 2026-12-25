package com.signalradar.pro

import android.app.*
import android.app.admin.DevicePolicyManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.*
import android.content.pm.*
import android.net.ConnectivityManager
import android.os.Process
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.security.MessageDigest

@Composable internal fun Usage() {
    val c=LocalContext.current
    var msg by remember { mutableStateOf("Usage access allows Android to return totals by UID. Shared IDs combine apps.") }
    val scope=rememberCoroutineScope()
    Panel("APP DATA  /  LAST 24 HOURS") {
        Shortcut("Manage usage access",Settings.ACTION_USAGE_ACCESS_SETTINGS)
        for((label,type) in mapOf("Wi-Fi" to ConnectivityManager.TYPE_WIFI,"Mobile" to ConnectivityManager.TYPE_MOBILE)) {
            OutlinedButton(onClick={
                msg="Loading $label…"
                scope.launch {
                    msg=withContext(Dispatchers.IO) {
                        runCatching {
                            val ops=c.getSystemService(AppOpsManager::class.java)
                            check(ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,Process.myUid(),c.packageName)==AppOpsManager.MODE_ALLOWED)
                            val apps=c.visibleApps().associate { it.uid to it.title }
                            val now=System.currentTimeMillis()
                            val totals=mutableMapOf<Int,Long>()
                            val bg=mutableMapOf<Int,Long>()
                            c.getSystemService(NetworkStatsManager::class.java).querySummary(type,null,now-86400000L,now).use { stats ->
                                val b=NetworkStats.Bucket()
                                while(stats.hasNextBucket() && stats.getNextBucket(b)) {
                                    val bytes=b.rxBytes+b.txBytes
                                    totals[b.uid]=(totals[b.uid] ?: 0L)+bytes
                                    if(b.state==NetworkStats.Bucket.STATE_DEFAULT) bg[b.uid]=(bg[b.uid] ?: 0L)+bytes
                                }
                            }
                            "$label · top 15 UIDs\n"+totals.entries.sortedByDescending { it.value }.take(15).joinToString("\n\n") { (uid,total) ->
                                (apps[uid] ?: "UID $uid")+" · "+Formatter.formatShortFileSize(c,total)+"\nBackground "+Formatter.formatShortFileSize(c,bg[uid] ?: 0)
                            }.ifBlank { "No records" }
                        }.getOrDefault("Usage unavailable. Grant usage access, then retry. Carrier data may be restricted.")
                    }
                }
            }) { Text("Load $label totals") }
        }
        Text(msg)
    }
}

@Composable internal fun Audit() {
    val c=LocalContext.current
    val pm=c.packageManager
    val prefs=c.getSharedPreferences("certs",0)
    val apps by produceState(initialValue=emptyList<AppRow>()) { value=c.visibleApps() }
    var query by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<AppRow?>(null) }
    Panel("PATCH ADVISORIES") {
        Text("Android patch level · "+android.os.Build.VERSION.SECURITY_PATCH)
        Text("Look up a published advisory. A patch date alone cannot determine whether this build is affected.")
        var advisory by remember { mutableStateOf("") }
        OutlinedTextField(advisory,{advisory=it.trim().uppercase()},singleLine=true,label={Text("CVE identifier")})
        AdvisoryShelf(advisory)
        fun browse(url:String) { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(url))) } }
        Button(enabled=advisory.matches(Regex("CVE-[0-9]{4}-[0-9]{4,12}")),onClick={browse("https://nvd.nist.gov/vuln/detail/"+advisory)}) { Text("Open NVD advisory") }
        TextButton(onClick={browse("https://source.android.com/docs/security/bulletin")}) { Text("Android security bulletins") }
    }
    Panel("DEVICE ACCESS") {
        val admins=c.getSystemService(DevicePolicyManager::class.java).activeAdmins.orEmpty()
        Text("Device administrators\n"+admins.joinToString("\n"){it.packageName}.ifBlank { "None listed" })
        val services=c.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        Text("Enabled accessibility services\n"+services.joinToString("\n"){it.id}.ifBlank { "None listed" })
        Text("Screen lock · "+if(c.getSystemService(KeyguardManager::class.java).isDeviceSecure) "Configured" else "Not configured")
        Shortcut("Security settings",Settings.ACTION_SECURITY_SETTINGS)
        Shortcut("Accessibility",Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }
    Panel("APP AUDIT  /  ${apps.size} LAUNCHER APPS") {
        Text("Compare signers against a trusted baseline. Key rotation may change a legitimate signer.")
        OutlinedTextField(query,{query=it;target=null},label={Text("Search by app or package")})
        val app=target
        if(app==null) {
            apps.filter { it.title.contains(query,true)||it.pkg.contains(query,true) }.take(12).forEach { row ->
                TextButton(onClick={target=row}) { Text(row.title+"\n"+row.pkg) }
            }
        } else {
            TextButton(onClick={target=null}) { Text("Back to matches") }
            val info=remember(app) { runCatching {pm.getPackageInfo(app.pkg,PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS)}.getOrNull() }
            Text(app.pkg+" · "+info?.versionName)
            val digest=remember(app) { info?.signingInfo?.apkContentsSigners.orEmpty().map { sig ->
                MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02X".format(it) }
            }.sorted().joinToString("\n") }
            if(digest.isNotEmpty()) {
                var baseline by remember(app) { mutableStateOf(prefs.getString(app.pkg,null)) }
                Text("Signer SHA-256\n$digest")
                Text(when(baseline){null->"No baseline";digest->"Matches saved baseline";else->"Signer changed. Verify independently."})
                if(baseline==null) OutlinedButton(onClick={prefs.edit().putString(app.pkg,digest).apply();baseline=digest}) { Text("Trust this fingerprint") }
                else TextButton(onClick={prefs.edit().remove(app.pkg).apply();baseline=null}) { Text("Forget baseline") }
            }
            val grants=info?.requestedPermissions.orEmpty().filterIndexed { i,name ->
                val dangerous=runCatching { pm.getPermissionInfo(name,0).protection==PermissionInfo.PROTECTION_DANGEROUS }.getOrDefault(false)
                dangerous && ((info?.requestedPermissionsFlags?.getOrNull(i) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED)!=0
            }
            Text("Granted sensitive permissions\n"+grants.joinToString("\n"){it.substringAfterLast('.')}.ifBlank { "None reported" })
            OutlinedButton(onClick={c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+app.pkg)))}) { Text("Review in Android") }
        }
    }
}
