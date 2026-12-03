package com.example.audio.decode

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.data.logging.AppLogger
import com.example.domain.model.AnnouncementEvent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Поиск пользовательских MP3/WAV объявлений в выбранной через SAF папке.
 * Поддерживает имена файлов вида:
 * - "театральная_площадь.mp3" / "Театральная площадь.wav"
 * - "прибытие_цум.mp3" / "отправление_филармония.wav"
 */
@Singleton
class SafAudioMatcher @Inject constructor(
  @ApplicationContext private val context: Context,
  private val logger: AppLogger,
) {
  fun findMatchingAudioUri(folderUriString: String?, event: AnnouncementEvent): Uri? {
    if (folderUriString.isNullOrBlank()) return null
    return try {
      val treeUri = Uri.parse(folderUriString)
      val root = DocumentFile.fromTreeUri(context, treeUri) ?: return null
      if (!root.exists() || !root.isDirectory) return null

      val files =
        root.listFiles().filter { file ->
          val name = file.name?.lowercase().orEmpty()
          file.isFile && (name.endsWith(".mp3") || name.endsWith(".wav") || name.endsWith(".ogg") || name.endsWith(".m4a"))
        }
      if (files.isEmpty()) return null

      val normalizedStop = normalize(event.stopName)
      val prefixHint =
        when (event) {
          is AnnouncementEvent.Arrival -> listOf("приб", "arr", "остановка")
          is AnnouncementEvent.Departure -> listOf("отпр", "dep", "след")
        }

      // Сначала ищем точное совпадение с префиксом (прибытие/отправление)
      val exactPrefixed =
        files.firstOrNull { file ->
          val normName = normalize(file.name.orEmpty().substringBeforeLast('.'))
          normName.contains(normalizedStop) && prefixHint.any { normName.contains(it) }
        }
      if (exactPrefixed != null) {
        logger.dsp("SAF", "Найден файл объявления (с типом): ${exactPrefixed.name}")
        return exactPrefixed.uri
      }

      // Иначе ищем по названию остановки
      val byStopName =
        files.firstOrNull { file ->
          val normName = normalize(file.name.orEmpty().substringBeforeLast('.'))
          normName.contains(normalizedStop) || normalizedStop.contains(normName)
        }
      if (byStopName != null) {
        logger.dsp("SAF", "Найден файл объявления: ${byStopName.name}")
      }
      byStopName?.uri
    } catch (e: Exception) {
      logger.warn("SAF", "Не удалось прочитать папку SAF: ${e.message}")
      null
    }
  }

  fun countAudioFiles(folderUriString: String?): Int {
    if (folderUriString.isNullOrBlank()) return 0
    return runCatching {
      val root = DocumentFile.fromTreeUri(context, Uri.parse(folderUriString)) ?: return 0
      root.listFiles().count { file ->
        val name = file.name?.lowercase().orEmpty()
        file.isFile && (name.endsWith(".mp3") || name.endsWith(".wav") || name.endsWith(".ogg") || name.endsWith(".m4a"))
      }
    }.getOrDefault(0)
  }

  private fun normalize(raw: String): String =
    raw
      .lowercase()
      .replace('ё', 'е')
      .replace(Regex("[^a-zа-я0-9]"), "")
}
