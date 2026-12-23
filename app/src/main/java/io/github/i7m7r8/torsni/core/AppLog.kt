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
    @Synchronized fun add(tag: String, msg: String) {
        val line = "${fmt.format(Date())} [$tag] $msg"
        _lines.value = (_lines.value + line).takeLast(500)
    }
    fun info(tag: String, msg: String) = add(tag, msg)
    fun error(tag: String, msg: String) = add(tag, "ERROR: $msg")
    fun clear() { _lines.value = emptyList() }
}
