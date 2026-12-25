package com.signalradar.app.data

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.*
import com.signalradar.app.scan.*
import com.signalradar.app.net.Prefs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.security.MessageDigest

@Entity(primaryKeys = ["profile", "deviceId"])
data class Nickname(val profile: String, val deviceId: String, val label: String)

@Entity
data class Visit(val profile: String, val saved: Long, val title: String, val count: Int,
                 @PrimaryKey(autoGenerate = true) val id: Long = 0)

@Entity(primaryKeys = ["visitId", "deviceId"], foreignKeys = [
    ForeignKey(entity = Visit::class, parentColumns = ["id"], childColumns = ["visitId"], onDelete = ForeignKey.CASCADE)])
data class Reading(val visitId: Long, val deviceId: String, val label: String, val source: String,
                   val signal: Int?, val assessment: String, val trusted: Boolean, val seen: Long)

@Dao
abstract class JournalDao {
    @Query("SELECT * FROM Visit WHERE profile=:profile ORDER BY saved DESC, id DESC")
    abstract fun visits(profile: String): Flow<List<Visit>>
    @Query("SELECT * FROM Nickname WHERE profile=:profile")
    abstract fun names(profile: String): Flow<List<Nickname>>
    @Query("SELECT * FROM Reading WHERE visitId=:id ORDER BY label,deviceId")
    abstract suspend fun rows(id: Long): List<Reading>
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun put(name: Nickname)
    @Query("DELETE FROM Nickname WHERE profile=:profile AND deviceId=:key")
    abstract suspend fun forget(profile: String, key: String)
    @Insert abstract suspend fun insertVisit(visit: Visit): Long
    @Insert abstract suspend fun insertRows(rows: List<Reading>)
    @Query("DELETE FROM Visit WHERE id=:id") abstract suspend fun delete(id: Long)
    @Query("DELETE FROM Visit WHERE profile=:profile") abstract suspend fun clear(profile: String)
    @Query("DELETE FROM Nickname WHERE profile=:profile") abstract suspend fun clearNames(profile: String)
    @Transaction open suspend fun removeProfile(profile: String) {
        clear(profile)
        clearNames(profile)
    }
    @Query("DELETE FROM Visit WHERE saved < :cutoff") abstract suspend fun prune(cutoff: Long)

    @Transaction
    open suspend fun save(visit: Visit, rows: List<Reading>): Long {
        require(rows.isNotEmpty())
        val id = insertVisit(visit.copy(count = rows.size))
        insertRows(rows.map { it.copy(visitId = id) })
        return id
    }
}

@Database(entities = [Visit::class, Reading::class, Nickname::class], version = 1, exportSchema = false)
abstract class JournalDb : RoomDatabase() {
    abstract fun journal(): JournalDao
    companion object {
        @Volatile private var instance: JournalDb? = null
        fun open(app: Application) = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(app, JournalDb::class.java, "journal.db").build().also { instance = it }
        }
    }
}

data class Change(val row: Reading, val status: String, val delta: Int? = null)

fun compareScans(older: List<Reading>?, newer: List<Reading>): List<Change> {
    if (older == null) return newer.map { Change(it, "Observed") }
    val previous = older.associateBy { it.deviceId }
    val current = newer.mapTo(hashSetOf()) { it.deviceId }
    return newer.map { r ->
        val old = previous[r.deviceId]
        when {
            old == null -> Change(r, "New")
            else -> Change(r, "Present", if (r.signal != null && old.signal != null) r.signal - old.signal else null)
        }
    } + older.filterNot { it.deviceId in current }.map { Change(it, "Missing") }
}

fun Device.liveRadio() = source in setOf(Source.BLE, Source.CLASSIC, Source.WIFI) && !isStale

fun capture(devices: List<Device>, trusted: Set<String>, names: Map<String, String>, profile: String): List<Reading> {
    val digest = MessageDigest.getInstance("SHA-256")
    return devices.filter { it.liveRadio() }.map { d ->
        val id = digest.digest(("$profile|" + d.key).toByteArray()).take(12).joinToString("") { "%02x".format(it) }
        Reading(0, id, names[d.key] ?: d.category, d.source.label, d.rssi,
            d.topFlag?.let { it.kind.label + " (" + it.confidence.label + ")" } ?: "No flag",
            d.key in trusted, d.lastSeen)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class JournalModel(app: Application) : AndroidViewModel(app) {
    private val dao = JournalDb.open(app).journal()
    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val profile = ScanEngine.profile
    private fun fail(e: Throwable) {
        if (e is CancellationException) throw e
        message.value = "Local storage unavailable. Check free space and retry."
    }
    val names = profile.flatMapLatest { p ->
        dao.names(p).map { list -> p to list.associate { it.deviceId to it.label } }
    }.catch { fail(it) }.stateIn(viewModelScope, SharingStarted.Eagerly, "" to emptyMap<String,String>())
    val visits = profile.flatMapLatest { p ->
        dao.visits(p).map { p to it }
    }.catch { fail(it) }.stateIn(viewModelScope, SharingStarted.Eagerly, "" to emptyList<Visit>())

    init {
        viewModelScope.launch {
            while (isActive) {
                try { dao.prune(System.currentTimeMillis() - 30L * 86400000L) } catch (e: Exception) { fail(e) }
                delay(3600000L)
            }
        }
    }
    private fun update(block: suspend () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try { block() } catch (e: Exception) { fail(e) } finally { busy.value = false }
        }
    }
    fun rename(p: String, key: String, name: String) = update {
        if (name.isBlank()) dao.forget(p, key) else dao.put(Nickname(p, key, name.trim().take(48)))
    }
    fun save(p: String, title: String, devices: List<Device>, labels: Map<String,String>, trusted: Set<String>) = update {
        val now = System.currentTimeMillis()
        val records = withContext(Dispatchers.Default) { capture(devices, trusted, labels, p) }
        if (records.isEmpty()) message.value = "No fresh radio observations to save."
        else {
            dao.save(Visit(p, now, title.trim().take(60).ifEmpty { "$p scan" }, records.size), records)
            message.value = "Saved ${records.size} observations in $p."
        }
    }
    suspend fun compare(old: Visit?, new: Visit): List<Change> = withContext(Dispatchers.IO) {
        require(old == null || old.profile == new.profile)
        compareScans(old?.let { dao.rows(it.id) }, dao.rows(new.id))
    }
    fun addProfile(name: String) = update {
        Prefs.addProfile(getApplication(), name)
        ScanEngine.switchProfile(name)
        message.value = null
    }
    fun deleteProfile(p: String) = update {
        require(p !in Prefs.builtIn)
        dao.removeProfile(p)
        if (profile.value == p) ScanEngine.switchProfile("Home")
        Prefs.removeProfile(getApplication(), p)
        message.value = null
    }
    fun remove(id: Long) = update { dao.delete(id) }
    fun clear(p: String) = update { dao.clear(p) }
}
