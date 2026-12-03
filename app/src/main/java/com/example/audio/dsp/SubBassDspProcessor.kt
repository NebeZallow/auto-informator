package com.example.audio.dsp

import com.example.domain.model.DspOutputMode
import com.example.domain.model.DspSettings
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Потоковый DSP-процессор безграничного Sub-Bass (от 0 Гц без High-Pass / Subsonic срезов).
 *
 * Архитектура обработки:
 * 1. Отсутствие каких-либо фильтров высоких частот (HPF = OFF) — весь спектр от 0 Гц проходит свободно.
 * 2. Каскад из двух биквадратных фильтров нижних частот Баттерворта (4-й порядок, 24 дБ/окт)
 *    с регулируемой частотой среза 80–100 Гц и вычислениями в Double для точности на низких частотах.
 * 3. Параллельный генератор субгармоник (f0/2) по огибающей речи для плотного отклика сабвуфера Edifier T5.
 * 4. Нелинейный сатуратор (tanh + чётная гармоника) для «зудящего» резонансного эффекта обшивки.
 * 5. Непрерывный фоновый синус 15 Гц (минимальная амплитуда) против засыпания Bluetooth-колонки JBL Flip 5.
 */
class SubBassDspProcessor(
  private val sampleRate: Int = SAMPLE_RATE_HZ,
) {
  companion object {
    const val SAMPLE_RATE_HZ = 44_100
    private const val KEEP_ALIVE_FREQ_HZ = 15.0
    private const val SUB_HARMONIC_FREQ_HZ = 46.0
  }

  // Состояния 1-го и 2-го каскадов биквадратного ФНЧ Баттерворта (Direct Form II Transposed)
  private var bq1z1 = 0.0
  private var bq1z2 = 0.0
  private var bq2z1 = 0.0
  private var bq2z2 = 0.0

  // Коэффициенты биквадрата
  private var b0 = 0.0
  private var b1 = 0.0
  private var b2 = 0.0
  private var a1 = 0.0
  private var a2 = 0.0
  private var cachedCutoffHz = -1f

  // Фазовые аккумуляторы и огибающая
  private var keepAlivePhase = 0.0
  private var subHarmonicPhase = 0.0
  private var envelope = 0.0

  @Volatile
  var settings: DspSettings = DspSettings()
    set(value) {
      field = value
      if (value.lowPassCutoffHz != cachedCutoffHz) {
        updateButterworthLowPass(value.lowPassCutoffHz.coerceIn(80f, 100f))
      }
    }

  init {
    updateButterworthLowPass(settings.lowPassCutoffHz)
  }

  fun resetFilterState() {
    bq1z1 = 0.0
    bq1z2 = 0.0
    bq2z1 = 0.0
    bq2z2 = 0.0
    envelope = 0.0
  }

  private fun updateButterworthLowPass(cutoffHz: Float) {
    cachedCutoffHz = cutoffHz
    val omega = 2.0 * PI * cutoffHz.toDouble() / sampleRate.toDouble()
    val sinW = sin(omega)
    val cosW = cos(omega)
    // Q = 1 / sqrt(2) для классической характеристики Баттерворта без горба на срезе
    val q = 1.0 / sqrt(2.0)
    val alpha = sinW / (2.0 * q)

    val a0 = 1.0 + alpha
    b0 = ((1.0 - cosW) * 0.5) / a0
    b1 = (1.0 - cosW) / a0
    b2 = ((1.0 - cosW) * 0.5) / a0
    a1 = (-2.0 * cosW) / a0
    a2 = (1.0 - alpha) / a0
  }

  /**
   * Обрабатывает буфер входного моно-сигнала [input] (или тишины, если input == null)
   * и записывает результат в [output]. Возвращает пиковую/RMS метрику суббаса для VU-индикатора.
   */
  fun processBlock(input: FloatArray?, output: FloatArray): Float {
    val cfg = settings
    if (cfg.lowPassCutoffHz != cachedCutoffHz) {
      updateButterworthLowPass(cfg.lowPassCutoffHz.coerceIn(80f, 100f))
    }

    val boostGain = 10.0.pow(cfg.subBassBoostDb.toDouble() / 20.0)
    val drive = 1.0 + cfg.overdriveIntensity.toDouble() * 5.5
    val keepAliveStep = 2.0 * PI * KEEP_ALIVE_FREQ_HZ / sampleRate.toDouble()
    val subStep = 2.0 * PI * SUB_HARMONIC_FREQ_HZ / sampleRate.toDouble()
    val keepAliveAmp = if (cfg.keepAlive15HzEnabled) cfg.keepAliveAmplitude.toDouble() else 0.0
    val bassOnly = cfg.outputMode == DspOutputMode.BASS_ONLY

    var bassEnergySum = 0.0

    for (i in output.indices) {
      val dry = if (input != null && i < input.size) input[i].toDouble() else 0.0

      // Каскад 1: Биквадрат Баттерворта (LPF 80-100 Гц, Direct Form II Transposed)
      val stage1 = b0 * dry + bq1z1
      bq1z1 = b1 * dry - a1 * stage1 + bq1z2
      bq1z2 = b2 * dry - a2 * stage1

      // Каскад 2: Крутой спад 24 дБ/окт выше частоты среза, 0 Гц полностью открыты
      val lpfSample = b0 * stage1 + bq2z1
      bq2z1 = b1 * stage1 - a1 * lpfSample + bq2z2
      bq2z2 = b2 * stage1 - a2 * lpfSample

      // Детектор огибающей по отфильтрованной низкочастотной составляющей (исключает паразитный гул от шипящих 1+ кГц)
      val absLow = abs(lpfSample)
      envelope =
        if (absLow > envelope) {
          envelope * 0.96 + absLow * 0.04
        } else {
          envelope * 0.9992 + absLow * 0.0008
        }

      // Субгармонический фундамент 46 Гц, привязанный к огибающей низких частот
      val subFundamental = sin(subHarmonicPhase) * envelope * 0.42
      subHarmonicPhase += subStep
      if (subHarmonicPhase >= 2.0 * PI) subHarmonicPhase -= 2.0 * PI

      // Усиление Sub-Bass (от 0 Гц без High-Pass срезов)
      val rawSub = (lpfSample + subFundamental) * boostGain

      // Нелинейный сатуратор/овердрайв по низам для «зудящего» резонансного эффекта обшивки
      val saturatedSub =
        if (cfg.overdriveIntensity > 0.01f) {
          val driven = rawSub * drive
          val softClip = tanh(driven)
          val rattleHarmonic = 0.22 * cfg.overdriveIntensity * softClip * abs(softClip)
          (softClip + rattleHarmonic) * 0.82
        } else {
          tanh(rawSub)
        }

      bassEnergySum += saturatedSub * saturatedSub

      // Неслышимый сигнал 15 Гц против засыпания JBL Flip 5
      val keepAliveSample =
        if (keepAliveAmp > 0.0) {
          val s = sin(keepAlivePhase) * keepAliveAmp
          keepAlivePhase += keepAliveStep
          if (keepAlivePhase >= 2.0 * PI) keepAlivePhase -= 2.0 * PI
          s
        } else {
          0.0
        }

      val mixed =
        if (bassOnly) {
          saturatedSub + keepAliveSample
        } else {
          // Полный диапазон: чистая речь + мощный суббас снизу + мягкий лимитер
          tanh(dry * 0.78 + saturatedSub * 0.85) + keepAliveSample
        }

      output[i] = mixed.coerceIn(-0.98, 0.98).toFloat()
    }

    val rms = sqrt(bassEnergySum / output.size.coerceAtLeast(1))
    return (rms * 1.8).coerceIn(0.0, 1.0).toFloat()
  }
}
