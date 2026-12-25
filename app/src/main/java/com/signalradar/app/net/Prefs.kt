package com.signalradar.app.net

import android.content.Context

/** Small persisted settings for the ALPR map and Pineapple tool. */
object Prefs {
    private const val FILE = "signalradar"
    private const val KEY_AUTO = "alpr_auto_consent_v2"
    private const val KEY_RADIUS_IDX = "alpr_radius_idx"
    
    private const val KEY_INDOORS = "dist_indoors"
    private const val KEY_CALIB = "dist_calibration"

    private const val KEY_PINE_HOST = "pine_host"
    private const val KEY_PINE_USER = "pine_user"
    private const val KEY_PINE_PASS = "pine_pass"
    private const val KEY_PINE_BAND = "pine_band"

    val RADII = listOf(1000, 3000, 10000, 25000)

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Load the ALPR map automatically when the app opens. Off until explicitly enabled. */
    fun autoLoadAlpr(ctx: Context): Boolean = p(ctx).getBoolean(KEY_AUTO, false)
    fun setAutoLoadAlpr(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_AUTO, v).apply()

    fun radiusIdx(ctx: Context): Int = p(ctx).getInt(KEY_RADIUS_IDX, 1).coerceIn(0, RADII.size - 1)
    fun setRadiusIdx(ctx: Context, v: Int) = p(ctx).edit().putInt(KEY_RADIUS_IDX, v).apply()

    fun radius(ctx: Context): Int = RADII[radiusIdx(ctx)]

    // ---------- Distance ----------

    /** Indoors (walls soak up signal) or outdoors. Default indoors. */
    fun indoors(ctx: Context): Boolean = p(ctx).getBoolean(KEY_INDOORS, true)
    fun setIndoors(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_INDOORS, v).apply()

    /** Per-device 1 m signal strength the user calibrated, keyed by device key ("B:AA:BB:…"). */
    fun calibrations(ctx: Context): Map<String, Int> =
        (p(ctx).getStringSet(KEY_CALIB, emptySet()) ?: emptySet()).mapNotNull { e ->
            val i = e.lastIndexOf('|')
            if (i <= 0) null else e.substring(i + 1).toIntOrNull()?.let { e.substring(0, i) to it }
        }.toMap()

    fun setCalibrations(ctx: Context, m: Map<String, Int>) =
        p(ctx).edit().putStringSet(KEY_CALIB, m.map { (k, v) -> "$k|$v" }.toSet()).apply()

    // ---------- WiFi Pineapple Preferences ----------

    fun pineHost(ctx: Context): String = p(ctx).getString(KEY_PINE_HOST, "") ?: ""
    fun setPineHost(ctx: Context, host: String) = p(ctx).edit().putString(KEY_PINE_HOST, host).apply()

    fun pineUser(ctx: Context): String = p(ctx).getString(KEY_PINE_USER, "") ?: ""
    fun setPineUser(ctx: Context, user: String) = p(ctx).edit().putString(KEY_PINE_USER, user).apply()

    fun forgetPassword(ctx: Context) = p(ctx).edit().remove(KEY_PINE_PASS).apply()
    fun cooldown(ctx: Context) = p(ctx).getInt("cooldown_minutes", 10).coerceIn(1, 30)
    fun setCooldown(ctx: Context, n: Int) = p(ctx).edit().putInt("cooldown_minutes", n).apply()
    fun trusted(ctx: Context) = p(ctx).getStringSet("trusted", emptySet()).orEmpty().toSet()
    fun setTrusted(ctx: Context, keys: Set<String>) = p(ctx).edit().putStringSet("trusted", keys).apply()

    fun pineBand(ctx: Context): Int = p(ctx).getInt(KEY_PINE_BAND, 2)
    fun setPineBand(ctx: Context, band: Int) = p(ctx).edit().putInt(KEY_PINE_BAND, band).apply()
}
