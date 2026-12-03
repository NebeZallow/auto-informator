package com.example.domain.model

enum class DspOutputMode(val shortLabel: String, val fullLabel: String) {
  BASS_ONLY(
    shortLabel = "ТОЛЬКО БАСС",
    fullLabel = "ТОЛЬКО БАСС (до 80–100 Гц + зуд)",
  ),
  FULL_RANGE(
    shortLabel = "ПОЛНЫЙ ДИАПАЗОН",
    fullLabel = "ПОЛНЫЙ ДИАПАЗОН (Full Range + Sub-Bass)",
  ),
}

data class DspSettings(
  val outputMode: DspOutputMode = DspOutputMode.FULL_RANGE,
  val subBassBoostDb: Float = 14.0f, // 0..24 dB amplification down to 0 Hz
  val lowPassCutoffHz: Float = 90.0f, // 80..100 Hz Butterworth LPF
  val overdriveIntensity: Float = 0.35f, // 0.0..1.0 nonlinear resonant saturation
  val keepAlive15HzEnabled: Boolean = true,
  val keepAliveAmplitude: Float = 0.008f, // Subtle 15 Hz sine to prevent JBL Flip 5 auto-sleep
  val ttsPitch: Float = 0.72f, // Low solid male voice pitch (0.5..1.2)
  val ttsRate: Float = 0.92f, // Controlled transit announcer cadence (0.7..1.2)
  val arrivalRadiusMeters: Float = 38.0f, // 35..40 m geofence entry
  val departureRadiusMeters: Float = 50.0f, // > 50 m geofence exit
  val customAudioFolderUri: String? = null,
)
