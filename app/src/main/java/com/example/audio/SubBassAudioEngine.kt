package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.audio.decode.PcmAudioDecoder
import com.example.audio.decode.SafAudioMatcher
import com.example.audio.dsp.SubBassDspProcessor
import com.example.data.logging.AppLogger
import com.example.domain.model.AnnouncementEvent
import com.example.domain.model.DspSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * Потоковый аудио-движок на базе [AudioTrack] (PCM Float 44.1 кГц) + [TextToSpeech.synthesizeToFile].
 * Обеспечивает:
 * - Непрерывную генерацию 15 Гц сигнала против засыпания Bluetooth-колонки JBL Flip 5.
 * - Мгновенное переключение режимов «ТОЛЬКО БАСС» <-> «ПОЛНЫЙ ДИАПАЗОН» и параметров DSP на лету.
 * - Подхват пользовательских MP3/WAV из SAF-папки с fallback на низкий мужской голос TTS.
 */
@Singleton
class SubBassAudioEngine @Inject constructor(
  @ApplicationContext private val context: Context,
  private val decoder: PcmAudioDecoder,
  private val safMatcher: SafAudioMatcher,
  private val audioFocusController: AudioFocusController,
  private val logger: AppLogger,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val dspProcessor = SubBassDspProcessor(SubBassDspProcessor.SAMPLE_RATE_HZ)
  private val ttsMutex = Mutex()

  private val pcmQueue = ConcurrentLinkedQueue<FloatArray>()
  @Volatile
  private var activeClip: FloatArray? = null
  private var activeClipOffset = 0

  @Volatile
  private var isEngineRunning = false
  private var renderJob: Job? = null
  private var audioTrack: AudioTrack? = null

  private var tts: TextToSpeech? = null
  private var ttsReadyDeferred = CompletableDeferred<Boolean>()
  private val utteranceCallbacks = mutableMapOf<String, CompletableDeferred<Boolean>>()

  private val _subBassMeter = MutableStateFlow(0f)
  val subBassMeter: StateFlow<Float> = _subBassMeter.asStateFlow()

  private val _isSpeaking = MutableStateFlow(false)
  val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

  fun updateSettings(settings: DspSettings) {
    dspProcessor.settings = settings
  }

  fun startStream() {
    if (isEngineRunning) return
    isEngineRunning = true
    initTtsIfNeeded()

    renderJob =
      scope.launch {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val sampleRate = SubBassDspProcessor.SAMPLE_RATE_HZ
        val minBufBytes =
          AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
          )
        val frameSizeSamples = 1024
        val bufferBytes = maxOf(minBufBytes, frameSizeSamples * 4 * 4)

        val track =
          runCatching {
            AudioTrack.Builder()
              .setAudioAttributes(
                AudioAttributes.Builder()
                  .setUsage(AudioAttributes.USAGE_MEDIA)
                  .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                  .build()
              )
              .setAudioFormat(
                AudioFormat.Builder()
                  .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                  .setSampleRate(sampleRate)
                  .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                  .build()
              )
              .setTransferMode(AudioTrack.MODE_STREAM)
              .setBufferSizeInBytes(bufferBytes)
              .build()
          }.getOrNull()

        if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
          logger.error("AudioTrack", "Не удалось инициализировать AudioTrack PCM_FLOAT")
          isEngineRunning = false
          return@launch
        }

        audioTrack = track
        track.play()
        logger.dsp("AudioTrack", "Потоковый DSP-выход запущен (44100 Hz, PCM_FLOAT, keep-alive 15 Гц)")

        val chunkIn = FloatArray(frameSizeSamples)
        val chunkOut = FloatArray(frameSizeSamples)
        var hadFocus = false

        try {
          while (isActive && isEngineRunning) {
            val hasSpeech = fillInputChunk(chunkIn)
            if (hasSpeech && !hadFocus) {
              audioFocusController.requestAnnouncementFocus()
              hadFocus = true
              _isSpeaking.value = true
            } else if (!hasSpeech && hadFocus) {
              audioFocusController.abandonFocus()
              hadFocus = false
              _isSpeaking.value = false
            }

            val level =
              dspProcessor.processBlock(
                input = if (hasSpeech) chunkIn else null,
                output = chunkOut,
              )
            _subBassMeter.value = level

            track.write(chunkOut, 0, chunkOut.size, AudioTrack.WRITE_BLOCKING)
          }
        } catch (e: Exception) {
          logger.error("AudioTrack", "Сбой аудиопотока DSP", e)
        } finally {
          if (hadFocus) audioFocusController.abandonFocus()
          _isSpeaking.value = false
          _subBassMeter.value = 0f
          runCatching {
            track.pause()
            track.flush()
            track.release()
          }
          audioTrack = null
          logger.dsp("AudioTrack", "Потоковый DSP-выход остановлен")
        }
      }
  }

  fun stopStream() {
    isEngineRunning = false
    pcmQueue.clear()
    activeClip = null
    activeClipOffset = 0
    renderJob?.cancel()
    renderJob = null
  }

  fun shutdown() {
    stopStream()
    runCatching {
      tts?.stop()
      tts?.shutdown()
    }
    tts = null
  }

  private fun fillInputChunk(dest: FloatArray): Boolean {
    var written = 0
    var hasAudio = false

    while (written < dest.size) {
      var clip = activeClip
      if (clip == null) {
        clip = pcmQueue.poll()
        if (clip != null) {
          activeClip = clip
          activeClipOffset = 0
        }
      }

      if (clip == null) {
        dest.fill(0f, written, dest.size)
        break
      }

      hasAudio = true
      val remaining = clip.size - activeClipOffset
      val toCopy = min(remaining, dest.size - written)
      System.arraycopy(clip, activeClipOffset, dest, written, toCopy)
      written += toCopy
      activeClipOffset += toCopy

      if (activeClipOffset >= clip.size) {
        activeClip = null
        activeClipOffset = 0
      }
    }
    return hasAudio
  }

  fun announceEvent(event: AnnouncementEvent, settings: DspSettings) {
    scope.launch {
      startStream()
      updateSettings(settings)

      // 1. Попытка найти пользовательский MP3/WAV в папке SAF
      val customUri = safMatcher.findMatchingAudioUri(settings.customAudioFolderUri, event)
      if (customUri != null) {
        val pcm = decoder.decodeMediaUri(customUri)
        if (pcm.isNotEmpty()) {
          enqueuePcm(pcm, "SAF-файл (${event.stopName})")
          return@launch
        }
      }

      // 2. Fallback: встроенный русский TTS -> WAV -> PCM -> DSP
      synthesizeAndEnqueue(event.spokenText, settings)
    }
  }

  fun playTestAnnouncement(settings: DspSettings) {
    val testPhrase =
      "Внимание! Тест сабвуфера и автоинформатора. Осторожно, двери закрываются. Следующая остановка — Театральная площадь."
    scope.launch {
      startStream()
      updateSettings(settings)
      synthesizeAndEnqueue(testPhrase, settings)
    }
  }

  private suspend fun synthesizeAndEnqueue(text: String, settings: DspSettings) {
    ttsMutex.withLock {
      initTtsIfNeeded()
      val ready = withTimeoutOrNull(5_000L) { ttsReadyDeferred.await() } ?: false
      val engine = tts
      if (!ready || engine == null) {
        logger.warn("TTS", "TextToSpeech не готов, генерация тестового саб-импульса")
        enqueueFallbackSubChime()
        return
      }

      engine.setPitch(settings.ttsPitch.coerceIn(0.5f, 1.3f))
      engine.setSpeechRate(settings.ttsRate.coerceIn(0.6f, 1.3f))

      val outFile = File(context.cacheDir, "tts_${UUID.randomUUID()}.wav")
      val utteranceId = UUID.randomUUID().toString()
      val doneDeferred = CompletableDeferred<Boolean>()
      synchronized(utteranceCallbacks) {
        utteranceCallbacks[utteranceId] = doneDeferred
      }

      val res = engine.synthesizeToFile(text, null, outFile, utteranceId)
      if (res != TextToSpeech.SUCCESS) {
        synchronized(utteranceCallbacks) { utteranceCallbacks.remove(utteranceId) }
        logger.error("TTS", "Ошибка вызова synthesizeToFile (code=$res)")
        enqueueFallbackSubChime()
        return
      }

      val synthOk = withTimeoutOrNull(12_000L) { doneDeferred.await() } ?: false
      if (synthOk && outFile.exists() && outFile.length() > 44) {
        val pcm = decoder.decodeWavFile(outFile)
        if (pcm.isNotEmpty()) {
          enqueuePcm(pcm, "TTS: «$text»")
        } else {
          logger.warn("TTS", "WAV-файл пуст после декодирования")
          enqueueFallbackSubChime()
        }
      } else {
        logger.warn("TTS", "Таймаут или сбой синтеза TTS -> запуск резервного саб-сигнала")
        enqueueFallbackSubChime()
      }
      runCatching { outFile.delete() }
    }
  }

  private fun enqueuePcm(pcm: FloatArray, sourceLabel: String) {
    pcmQueue.offer(pcm)
    logger.dsp(
      "Queue",
      "Поставлено в DSP-очередь: $sourceLabel (${pcm.size / SubBassDspProcessor.SAMPLE_RATE_HZ} сек)",
    )
  }

  /** Резервный двухтональный транзитный гонг + низкий 55 Гц удар на случай отсутствия TTS-пакета в эмуляторе. */
  private fun enqueueFallbackSubChime() {
    val sr = SubBassDspProcessor.SAMPLE_RATE_HZ
    val samples = FloatArray((sr * 1.6).toInt())
    for (i in samples.indices) {
      val t = i.toDouble() / sr
      val env = kotlin.math.exp(-t * 2.2)
      val sub = kotlin.math.sin(2.0 * Math.PI * 52.0 * t) * 0.65
      val chime =
        if (t < 0.6) {
          kotlin.math.sin(2.0 * Math.PI * 440.0 * t) * 0.25
        } else {
          kotlin.math.sin(2.0 * Math.PI * 554.37 * t) * 0.25
        }
      samples[i] = ((sub + chime) * env).toFloat()
    }
    pcmQueue.offer(samples)
  }

  private fun initTtsIfNeeded() {
    if (tts != null) return
    ttsReadyDeferred = CompletableDeferred()
    tts =
      TextToSpeech(context) { status ->
        if (status == TextToSpeech.SUCCESS) {
          val engine = tts
          if (engine != null) {
            val ru = Locale("ru", "RU")
            val langRes = engine.setLanguage(ru)
            if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
              logger.warn("TTS", "Русский голосовой пакет не найден на устройстве (code=$langRes)")
            } else {
              // Попытка выбрать мужской русский голос при наличии среди установленных голосов
              runCatching {
                val maleVoice =
                  engine.voices?.firstOrNull { v ->
                    v.locale.language == "ru" &&
                      (v.name.contains("male", true) || v.name.contains("ru-ru-x-ruf", true) || v.name.contains("dmitry", true))
                  }
                if (maleVoice != null) {
                  engine.voice = maleVoice
                  logger.dsp("TTS", "Выбран мужской голос: ${maleVoice.name}")
                }
              }
            }
            engine.setOnUtteranceProgressListener(
              object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                  if (utteranceId != null) {
                    synchronized(utteranceCallbacks) {
                      utteranceCallbacks.remove(utteranceId)?.complete(true)
                    }
                  }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                  if (utteranceId != null) {
                    synchronized(utteranceCallbacks) {
                      utteranceCallbacks.remove(utteranceId)?.complete(false)
                    }
                  }
                }
              }
            )
            logger.info("TTS", "TextToSpeech инициализирован")
            ttsReadyDeferred.complete(true)
          } else {
            ttsReadyDeferred.complete(false)
          }
        } else {
          logger.error("TTS", "Ошибка инициализации TextToSpeech (status=$status)")
          ttsReadyDeferred.complete(false)
        }
      }
  }
}
