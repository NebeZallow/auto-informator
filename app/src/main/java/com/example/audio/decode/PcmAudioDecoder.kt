package com.example.audio.decode

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.example.audio.dsp.SubBassDspProcessor
import com.example.data.logging.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * Декодер WAV и MP3/AAC аудиофайлов в моно PCM FloatArray (44100 Гц)
 * для последующей потоковой обработки в [SubBassDspProcessor].
 */
@Singleton
class PcmAudioDecoder @Inject constructor(
  @ApplicationContext private val context: Context,
  private val logger: AppLogger,
) {
  private val targetSampleRate = SubBassDspProcessor.SAMPLE_RATE_HZ

  fun decodeWavFile(file: File): FloatArray {
    val bytes = file.readBytes()
    return decodeWavBytes(bytes)
  }

  fun decodeWavBytes(bytes: ByteArray): FloatArray {
    if (bytes.size < 44) return FloatArray(0)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    // Поиск секций fmt и data внутри RIFF-контейнера
    var offset = 12
    var channels = 1
    var sampleRate = 22050
    var bitsPerSample = 16
    var dataOffset = -1
    var dataSize = 0

    while (offset + 8 <= bytes.size) {
      val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
      val chunkSize = buffer.getInt(offset + 4).coerceAtLeast(0)
      val chunkDataStart = offset + 8
      if (chunkId == "fmt " && chunkDataStart + 16 <= bytes.size) {
        channels = buffer.getShort(chunkDataStart + 2).toInt().coerceAtLeast(1)
        sampleRate = buffer.getInt(chunkDataStart + 4).coerceAtLeast(8000)
        bitsPerSample = buffer.getShort(chunkDataStart + 14).toInt()
      } else if (chunkId == "data") {
        dataOffset = chunkDataStart
        dataSize = min(chunkSize, bytes.size - chunkDataStart)
        break
      }
      offset = chunkDataStart + chunkSize + (chunkSize and 1)
    }

    if (dataOffset < 0 || dataSize <= 0) return FloatArray(0)

    val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
    val frameCount = dataSize / (bytesPerSample * channels)
    val mono = FloatArray(frameCount)

    for (frame in 0 until frameCount) {
      var sum = 0f
      for (ch in 0 until channels) {
        val pos = dataOffset + (frame * channels + ch) * bytesPerSample
        if (pos + bytesPerSample > bytes.size) break
        val sample =
          when (bitsPerSample) {
            16 -> buffer.getShort(pos).toFloat() / 32768f
            8 -> ((bytes[pos].toInt() and 0xFF) - 128) / 128f
            else -> buffer.getShort(pos).toFloat() / 32768f
          }
        sum += sample
      }
      mono[frame] = (sum / channels).coerceIn(-1f, 1f)
    }

    return resampleLinear(mono, sampleRate, targetSampleRate)
  }

  fun decodeMediaUri(uri: Uri): FloatArray {
    // Если файл является обычным WAV, используем быстрый WAV-декодер, иначе MediaCodec
    val mime = context.contentResolver.getType(uri).orEmpty()
    if (mime.contains("wav", ignoreCase = true) || uri.toString().endsWith(".wav", true)) {
      runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
          val wav = decodeWavBytes(stream.readBytes())
          if (wav.isNotEmpty()) return wav
        }
      }
    }

    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    return try {
      extractor.setDataSource(context, uri, null)
      var trackIndex = -1
      var format: MediaFormat? = null
      for (i in 0 until extractor.trackCount) {
        val trackFormat = extractor.getTrackFormat(i)
        val trackMime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()
        if (trackMime.startsWith("audio/")) {
          trackIndex = i
          format = trackFormat
          break
        }
      }
      if (trackIndex < 0 || format == null) {
        logger.warn("Decoder", "Аудиодорожка не найдена в файле: $uri")
        return FloatArray(0)
      }

      extractor.selectTrack(trackIndex)
      val trackMime = format.getString(MediaFormat.KEY_MIME)!!
      val sourceSampleRate =
        if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
          format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else {
          targetSampleRate
        }
      val sourceChannels =
        if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
          format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        } else {
          1
        }

      codec = MediaCodec.createDecoderByType(trackMime)
      codec.configure(format, null, null, 0)
      codec.start()

      val decodedSamples = ArrayList<Float>(targetSampleRate * 4)
      val bufferInfo = MediaCodec.BufferInfo()
      var inputDone = false
      var outputDone = false

      while (!outputDone) {
        if (!inputDone) {
          val inIndex = codec.dequeueInputBuffer(10_000)
          if (inIndex >= 0) {
            val inputBuffer = codec.getInputBuffer(inIndex)!!
            val sampleSize = extractor.readSampleData(inputBuffer, 0)
            if (sampleSize < 0) {
              codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
            } else {
              codec.queueInputBuffer(inIndex, 0, sampleSize, extractor.sampleTime, 0)
              extractor.advance()
            }
          }
        }

        val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
        if (outIndex >= 0) {
          val outBuffer = codec.getOutputBuffer(outIndex)
          if (outBuffer != null && bufferInfo.size > 0) {
            outBuffer.position(bufferInfo.offset)
            outBuffer.limit(bufferInfo.offset + bufferInfo.size)
            val shortBuf = outBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val shorts = ShortArray(shortBuf.remaining())
            shortBuf.get(shorts)
            var idx = 0
            while (idx + sourceChannels <= shorts.size) {
              var monoSum = 0f
              for (ch in 0 until sourceChannels) {
                monoSum += shorts[idx + ch] / 32768f
              }
              decodedSamples.add((monoSum / sourceChannels).coerceIn(-1f, 1f))
              idx += sourceChannels
            }
          }
          codec.releaseOutputBuffer(outIndex, false)
          if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
            outputDone = true
          }
        }
      }

      val rawArray = decodedSamples.toFloatArray()
      resampleLinear(rawArray, sourceSampleRate, targetSampleRate)
    } catch (e: Exception) {
      logger.error("Decoder", "Ошибка декодирования MP3/WAV ($uri)", e)
      FloatArray(0)
    } finally {
      runCatching { codec?.stop() }
      runCatching { codec?.release() }
      runCatching { extractor.release() }
    }
  }

  private fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
    if (input.isEmpty() || srcRate == dstRate) return input
    val ratio = srcRate.toDouble() / dstRate.toDouble()
    val outLen = (input.size / ratio).toInt().coerceAtLeast(1)
    val out = FloatArray(outLen)
    for (i in 0 until outLen) {
      val srcPos = i * ratio
      val idx0 = srcPos.toInt().coerceIn(0, input.lastIndex)
      val idx1 = (idx0 + 1).coerceIn(0, input.lastIndex)
      val frac = (srcPos - idx0).toFloat()
      out[i] = input[idx0] * (1f - frac) + input[idx1] * frac
    }
    return out
  }
}
