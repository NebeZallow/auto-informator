package com.example

import com.example.audio.dsp.SubBassDspProcessor
import com.example.domain.model.DspOutputMode
import com.example.domain.model.DspSettings
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class SubBassDspProcessorTest {

  @Test
  fun `keep alive 15 Hz signal produces non-zero output during silence`() {
    val processor = SubBassDspProcessor(44_100)
    processor.settings = DspSettings(
      outputMode = DspOutputMode.BASS_ONLY,
      keepAlive15HzEnabled = true,
      keepAliveAmplitude = 0.01f,
    )

    val out = FloatArray(4096)
    processor.processBlock(input = null, output = out)
    val peak = out.maxOf { abs(it) }
    assertTrue("Expected 15Hz keep-alive peak ~0.01, got $peak", peak in 0.005f..0.02f)
  }

  @Test
  fun `butterworth LPF attenuates 1kHz while passing 45Hz sub-bass in BASS_ONLY mode`() {
    val sr = 44_100
    val processor = SubBassDspProcessor(sr)
    processor.settings = DspSettings(
      outputMode = DspOutputMode.BASS_ONLY,
      subBassBoostDb = 12f,
      lowPassCutoffHz = 90f,
      overdriveIntensity = 0.2f,
      keepAlive15HzEnabled = false,
    )

    // Feed 45 Hz sub-bass sine
    val lowIn = FloatArray(4096) { i -> (0.25 * sin(2.0 * PI * 45.0 * i / sr)).toFloat() }
    val lowOut = FloatArray(4096)
    processor.processBlock(lowIn, lowOut)
    val lowRms = rms(lowOut.drop(2048))

    // Reset filter and feed 1200 Hz high frequency sine
    processor.resetFilterState()
    val highIn = FloatArray(4096) { i -> (0.25 * sin(2.0 * PI * 1200.0 * i / sr)).toFloat() }
    val highOut = FloatArray(4096)
    processor.processBlock(highIn, highOut)
    val highRms = rms(highOut.drop(2048))

    assertTrue("45Hz RMS ($lowRms) should vastly exceed attenuated 1200Hz RMS ($highRms)", lowRms > highRms * 10.0)
  }

  private fun rms(samples: List<Float>): Double {
    val sumSq = samples.sumOf { (it * it).toDouble() }
    return sqrt(sumSq / samples.size)
  }
}
