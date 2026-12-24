package io.github.i7m7r8.torsni.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppLog {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    // Dedupe/throttle: Tor repeats e.g. "giving Tor only an IP address"
    // per connection (100+ lines/sec in device log). Normalise away
    // timestamps/ports, show first, suppress repeats for 60s, then one
    // summary with the suppressed count.
    private data class Seen(var count: Int, var windowStartMs: Long)
    private val seen = HashMap<String, Seen>()
    private fun key(tag: String, msg: String) = tag + "|" + msg
        .replace(Regex("""\b\w{3} \d+ \d\d:\d\d:\d\d\.\d+\b"""), "")
        .replace(Regex("""port \d+"""), "port N")
        .replace(Regex("""\d+"""), "N")
    @Synchronized fun add(tag: String, msg: String) {
        val now = System.currentTimeMillis()
        val k = key(tag, msg)
        val s = seen.getOrPut(k) { Seen(0, now) }
        if (now - s.windowStartMs > 60_000) {
            if (s.count > 1) append(tag, "(repeated ${s.count - 1} more times, throttled)")
            s.count = 0; s.windowStartMs = now
        }
        s.count++
        if (s.count > 1) {
            if (s.count % 500 == 0) append(tag, "(still repeating: ${s.count} in 60s, throttled) " + msg.take(120))
            return
        }
        append(tag, msg)
    }
    private fun append(tag: String, msg: String) {
        _lines.value = (_lines.value + "${fmt.format(Date())} [$tag] $msg").takeLast(500)
    }
    fun info(tag: String, msg: String) = add(tag, msg)
    fun error(tag: String, msg: String) = add(tag, "ERROR: $msg")
    @Synchronized fun clear() { _lines.value = emptyList(); seen.clear() }
}
