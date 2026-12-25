package com.signalradar.app.net

import android.content.Context
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.settings by preferencesDataStore(
    name = "radar",
    produceMigrations = { ctx -> listOf(SharedPreferencesMigration(ctx, "signalradar",
        keysToMigrate = setOf("alpr_auto_consent_v2", "alpr_radius_idx", "dist_indoors",
            "dist_calibration", "pine_host", "pine_user", "pine_band", "trusted", "eco", "cooldown_minutes"))) }
)

/** One ordered writer. Synchronous scanner callbacks read an immutable in-memory snapshot. */
object Prefs {
    val RADII = listOf(1000, 3000, 10000, 25000)
    val builtIn = listOf("Home", "Work", "Vehicle")
    private val extra = stringSetPreferencesKey("custom_profiles")
    val profiles: List<String> get() = builtIn + get(extra, emptySet()).sorted()
    fun addProfile(ctx: Context, label: String) {
        require(label.isNotBlank() && label.length <= 24 && profiles.none { it.equals(label, true) })
        set(ctx, extra, get(extra, emptySet()) + label)
    }
    fun removeProfile(ctx: Context, label: String) {
        require(label !in builtIn)
        set(ctx, stringSetPreferencesKey("trusted_" + label), emptySet())
        set(ctx, extra, get(extra, emptySet()) - label)
    }
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val writes = kotlinx.coroutines.channels.Channel<suspend () -> Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    val failed = MutableStateFlow(false)
    @Volatile private var snapshot: Preferences? = null

    init {
        writer.launch {
            for (action in writes) {
                try { action() } catch (e: java.io.IOException) { failed.value = true }
            }
        }
    }

    suspend fun prepare(ctx: Context) = mutex.withLock {
        if (snapshot == null) {
            withContext(Dispatchers.IO) {
                ctx.getSharedPreferences("signalradar", Context.MODE_PRIVATE).edit().remove("pine_pass").commit()
            }
            snapshot = ctx.applicationContext.settings.data.first()
        }
    }

    @Synchronized private fun <T> set(ctx: Context, k: Preferences.Key<T>, v: T) {
        val app = ctx.applicationContext
        snapshot = requireNotNull(snapshot).toMutablePreferences().apply { this[k] = v }.toPreferences()
        writes.trySend { app.settings.edit { it[k] = v } }
    }

    private fun <T> get(k: Preferences.Key<T>, default: T) = snapshot?.get(k) ?: default
    fun profile() = get(stringPreferencesKey("profile"), "Home").takeIf { it in profiles } ?: "Home"
    fun setProfile(ctx: Context, v: String) = set(ctx, stringPreferencesKey("profile"), v)
    private fun trustKey() = stringSetPreferencesKey(if (profile() == "Home") "trusted" else "trusted_" + profile())
    fun trusted(ctx: Context) = get(trustKey(), emptySet())
    fun setTrusted(ctx: Context, keys: Set<String>) = set(ctx, trustKey(), keys.toSet())
    fun eco() = get(booleanPreferencesKey("eco"), false)
    fun setEco(ctx: Context, v: Boolean) = set(ctx, booleanPreferencesKey("eco"), v)
    fun cooldown(ctx: Context) = get(intPreferencesKey("cooldown_minutes"), 10).coerceIn(1, 30)
    fun setCooldown(ctx: Context, n: Int) = set(ctx, intPreferencesKey("cooldown_minutes"), n)
    fun autoLoadAlpr(ctx: Context) = get(booleanPreferencesKey("alpr_auto_consent_v2"), false)
    fun setAutoLoadAlpr(ctx: Context, v: Boolean) = set(ctx, booleanPreferencesKey("alpr_auto_consent_v2"), v)
    fun radiusIdx(ctx: Context) = get(intPreferencesKey("alpr_radius_idx"), 1).coerceIn(RADII.indices)
    fun setRadiusIdx(ctx: Context, v: Int) = set(ctx, intPreferencesKey("alpr_radius_idx"), v)
    fun radius(ctx: Context) = RADII[radiusIdx(ctx)]
    fun indoors(ctx: Context) = get(booleanPreferencesKey("dist_indoors"), true)
    fun setIndoors(ctx: Context, v: Boolean) = set(ctx, booleanPreferencesKey("dist_indoors"), v)
    fun calibrations(ctx: Context): Map<String, Int> =
        get(stringSetPreferencesKey("dist_calibration"), emptySet()).mapNotNull { e ->
            val i = e.lastIndexOf('|')
            if (i <= 0) null else e.substring(i + 1).toIntOrNull()?.let { e.substring(0, i) to it }
        }.toMap()
    fun setCalibrations(ctx: Context, m: Map<String, Int>) =
        set(ctx, stringSetPreferencesKey("dist_calibration"), m.map { (k, v) -> "$k|$v" }.toSet())
    /** What devices said about themselves, by address. Stays on this phone. */
    fun learned(): Map<String, com.signalradar.app.scan.Learned> =
        get(stringSetPreferencesKey("learned_devices"), emptySet()).mapNotNull { com.signalradar.app.scan.Learned.decode(it) }.toMap()
    fun setLearned(ctx: Context, m: Map<String, com.signalradar.app.scan.Learned>) =
        set(ctx, stringSetPreferencesKey("learned_devices"), m.map { (k, v) -> v.encode(k) }.toSet())
    /** The user's own names for Bluetooth codes nobody has published. Stays on this phone. */
    fun gattNotes(): Map<String, String> =
        get(stringSetPreferencesKey("gatt_notes"), emptySet()).associate { it.substringBefore('\t') to it.substringAfter('\t') }
    fun setGattNotes(ctx: Context, m: Map<String, String>) =
        set(ctx, stringSetPreferencesKey("gatt_notes"), m.map { (k, v) -> "$k\t$v" }.toSet())
    fun pineHost(ctx: Context) = get(stringPreferencesKey("pine_host"), "")
    fun setPineHost(ctx: Context, host: String) = set(ctx, stringPreferencesKey("pine_host"), host)
    fun pineUser(ctx: Context) = get(stringPreferencesKey("pine_user"), "")
    fun setPineUser(ctx: Context, user: String) = set(ctx, stringPreferencesKey("pine_user"), user)
    fun pineBand(ctx: Context) = get(intPreferencesKey("pine_band"), 2)
    fun setPineBand(ctx: Context, band: Int) = set(ctx, intPreferencesKey("pine_band"), band)
}
