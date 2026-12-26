package com.signalradar.app.root

import com.signalradar.app.wifi.cleanText
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import kotlin.concurrent.thread

/** Whether this phone lets the app act as root, and what to do when it doesn't. */
sealed class RootState(val text: String) {
    data object NotAsked : RootState("Not asked yet. Your root app asks you the first time you start a tool.")
    data object Asking : RootState("Waiting for your root app. Look for its question and allow Signal Radar Root.")
    data class Ready(val manager: String) : RootState("Working, through $manager.")
    data object Missing : RootState("No root found on this phone. The normal scanning still works.")
    data object Denied : RootState("Your root app said no. Open it, allow Signal Radar Root, then try again.")
    data class Broken(val why: String) : RootState("Root answered, but the tool couldn't start. $why")
}

/** Starts [RootHelper] for one job at a time. */
object Root {
    /** Changed only by the on-device tests, which bring their own stand-in. */
    @Volatile var su = "su"
    private val _state = MutableStateFlow<RootState>(RootState.NotAsked)
    val state: StateFlow<RootState> = _state

    private val WORD = Regex("[a-z0-9-]{1,24}")
    private val PATH = Regex("/[A-Za-z0-9/_=~.+-]+")

    /** Fixed words and numbers only. Anything else is a mistake in the app, and nothing runs. */
    fun command(apk: String, job: List<String>): String {
        require(job.isNotEmpty() && job.all { WORD.matches(it) }) { "Not a job" }
        require(PATH.matches(apk)) { "Unexpected app location" }
        return "CLASSPATH=$apk app_process /system/bin com.signalradar.app.root.RootHelper ${job.joinToString(" ")}"
    }

    interface Listener {
        fun fact(parts: List<String>) {}
        fun packet(timeUs: Long, data: ByteArray) {}
        fun bytes(data: ByteArray) {}
        fun note(text: String) {}
        /** Always called once, last. [problem] is null after an ordinary stop. */
        fun ended(problem: String?)
    }

    class Job internal constructor(private val process: Process) {
        @Volatile var stopping = false; private set
        /** Closing the helper's input tells it to put everything back and leave. */
        fun stop() { stopping = true; thread { try { process.outputStream.close() } catch (_: IOException) {} } }
        fun waitFor(ms: Long) = process.waitFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    fun start(ctx: Context, job: List<String>, to: Listener): Job? {
        val app = ctx.applicationContext
        val line = command(app.applicationInfo.sourceDir, job)
        if (_state.value !is RootState.Ready) _state.value = RootState.Asking
        val p = try { ProcessBuilder(su, "-c", line).start() } catch (_: IOException) {
            _state.value = RootState.Missing
            to.ended(RootState.Missing.text)
            return null
        }
        val run = Job(p)
        val complaint = StringBuilder()
        val errors = thread(isDaemon = true) { try { p.errorStream.bufferedReader().forEachLine { synchronized(complaint) { if (complaint.length < 2000) complaint.append(it).append('\n') } } } catch (_: IOException) {} }
        thread(name = "root-${job[0]}", isDaemon = true) {
            var hello = false
            var problem: String? = null
            try {
                val input = DataInputStream(p.inputStream.buffered(1 shl 16))
                while (true) {
                    val kind = input.read()
                    if (kind < 0) break
                    val size = input.readInt()
                    // Anything that isn't one of our messages means the helper never started.
                    if ((!hello && kind.toChar() != RootHelper.HELLO) || size !in 0..1_000_000) { problem = "Unexpected answer."; break }
                    val body = ByteArray(size).also { input.readFully(it) }
                    when (kind.toChar()) {
                        RootHelper.HELLO -> {
                            hello = true
                            if (String(body) != "0") { problem = "It isn't really root."; break }
                            if (_state.value !is RootState.Ready) _state.value = RootState.Ready(manager())
                        }
                        RootHelper.FACT -> to.fact(String(body).split('\t'))
                        RootHelper.PACKET -> to.packet(java.nio.ByteBuffer.wrap(body).long, body.copyOfRange(8, body.size))
                        RootHelper.BYTES -> to.bytes(body)
                        RootHelper.NOTE -> to.note(String(body))
                        RootHelper.KEEP -> String(body).let { Undo.set(app, it.substringBefore('='), it.substringAfter('=')) }
                        RootHelper.FAILED -> problem = String(body)
                        RootHelper.DONE -> break
                    }
                }
            } catch (_: EOFException) {
            } catch (e: IOException) { if (!run.stopping) problem = problem ?: "The connection to the root tool broke." }
            run.stop()
            if (!hello) {
                errors.join(500)
                val said = synchronized(complaint) { complaint.toString().trim() }
                _state.value = if (problem == null && (said.isEmpty() || said.contains("denied", true) || said.contains("not allowed", true))) RootState.Denied
                    else RootState.Broken(cleanText(said, 200) ?: problem ?: "")
                problem = _state.value.text
            }
            to.ended(problem)
        }
        return run
    }

    private fun manager(): String = try {
        val p = ProcessBuilder(su, "-v").redirectErrorStream(true).start()
        p.outputStream.close()
        val v = p.inputStream.bufferedReader().readLine().orEmpty()
        when {
            "magisk" in v.lowercase() -> "Magisk " + v.substringBefore(':')
            "kernelsu" in v.lowercase() || "ksu" in v.lowercase() -> "KernelSU " + v.substringBefore(':')
            "apatch" in v.lowercase() -> "APatch " + v.substringBefore(':')
            else -> cleanText(v, 40) ?: "your root app"
        }
    } catch (_: IOException) { "your root app" }
}

/** What a running tool changed, written down so it can be put back even if the phone restarts in the middle. */
object Undo {
    private val KNOWN = mapOf("doze" to "doze", "bluetooth log" to "log", "wifi" to "wifi")
    private fun store(ctx: Context) = ctx.getSharedPreferences("root_undo", Context.MODE_PRIVATE)
    private val _left = MutableStateFlow<List<String>>(emptyList())
    /** Leftover changes, as fixed words the helper understands. */
    val left: StateFlow<List<String>> = _left

    fun set(ctx: Context, what: String, value: String) {
        val key = KNOWN[what] ?: return
        val word = value.trim().replace(' ', '-').filter { it in 'a'..'z' || it == '-' }
        store(ctx).edit().apply { if (word.isEmpty()) remove(key) else putString(key, word) }.commit()
        load(ctx)
    }

    fun load(ctx: Context) { _left.value = store(ctx).all.entries.mapNotNull { (k, v) -> (v as? String)?.let { "$k-$it" } }.sorted() }
    fun clear(ctx: Context) { store(ctx).edit().clear().commit(); load(ctx) }

    fun plain(word: String): String = when (word.substringBefore('-')) {
        "log" -> "Android's Bluetooth log was left on"
        "wifi" -> "Wi-Fi was left switched to listening or off"
        else -> "Battery saving was left turned off for this app"
    }
}
