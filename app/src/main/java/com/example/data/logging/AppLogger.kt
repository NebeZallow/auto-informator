package com.example.data.logging

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class LogLevel(val badge: String) {
  INFO("INFO"),
  WARN("WARN"),
  ERROR("ERR"),
  DSP("DSP"),
  GEO("GEO"),
  NET("NET"),
}

data class LogEntry(
  val id: Long,
  val timestampText: String,
  val level: LogLevel,
  val tag: String,
  val message: String,
)

@Singleton
class AppLogger @Inject constructor() {
  private val maxEntries = 300
  private var nextId = 1L
  private val lock = Any()
  private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

  private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
  val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

  fun log(level: LogLevel, tag: String, message: String, throwable: Throwable? = null) {
    val fullMsg = if (throwable != null) "$message (${throwable.message ?: throwable.javaClass.simpleName})" else message
    runCatching {
      when (level) {
        LogLevel.ERROR -> Log.e("KirovTransit/$tag", fullMsg, throwable)
        LogLevel.WARN -> Log.w("KirovTransit/$tag", fullMsg)
        else -> Log.d("KirovTransit/$tag", fullMsg)
      }
    }
    synchronized(lock) {
      val entry =
        LogEntry(
          id = nextId++,
          timestampText = timeFormat.format(Date()),
          level = level,
          tag = tag,
          message = fullMsg,
        )
      val updated = (_logs.value + entry).takeLast(maxEntries)
      _logs.value = updated
    }
  }

  fun info(tag: String, msg: String) = log(LogLevel.INFO, tag, msg)
  fun warn(tag: String, msg: String) = log(LogLevel.WARN, tag, msg)
  fun error(tag: String, msg: String, t: Throwable? = null) = log(LogLevel.ERROR, tag, msg, t)
  fun dsp(tag: String, msg: String) = log(LogLevel.DSP, tag, msg)
  fun geo(tag: String, msg: String) = log(LogLevel.GEO, tag, msg)
  fun net(tag: String, msg: String) = log(LogLevel.NET, tag, msg)

  fun clear() {
    synchronized(lock) {
      _logs.value = emptyList()
    }
  }
}
