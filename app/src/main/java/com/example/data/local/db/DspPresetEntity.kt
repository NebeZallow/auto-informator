package com.example.data.local.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.domain.model.DspOutputMode
import com.example.domain.model.DspSettings

@Entity(tableName = "dsp_presets")
data class DspPresetEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0L,
  val name: String,
  val outputMode: String,
  val subBassBoostDb: Float,
  val lowPassCutoffHz: Float,
  val overdriveIntensity: Float,
  val keepAlive15HzEnabled: Boolean,
  val keepAliveAmplitude: Float,
  val ttsPitch: Float,
  val ttsRate: Float,
  val arrivalRadiusMeters: Float,
  val departureRadiusMeters: Float,
  val createdAtMillis: Long = System.currentTimeMillis(),
) {
  fun toDspSettings(existingFolderUri: String? = null): DspSettings {
    val mode =
      runCatching { DspOutputMode.valueOf(outputMode) }
        .getOrDefault(DspOutputMode.FULL_RANGE)
    return DspSettings(
      outputMode = mode,
      subBassBoostDb = subBassBoostDb,
      lowPassCutoffHz = lowPassCutoffHz,
      overdriveIntensity = overdriveIntensity,
      keepAlive15HzEnabled = keepAlive15HzEnabled,
      keepAliveAmplitude = keepAliveAmplitude,
      ttsPitch = ttsPitch,
      ttsRate = ttsRate,
      arrivalRadiusMeters = arrivalRadiusMeters,
      departureRadiusMeters = departureRadiusMeters,
      customAudioFolderUri = existingFolderUri,
    )
  }

  companion object {
    fun fromSettings(name: String, settings: DspSettings): DspPresetEntity =
      DspPresetEntity(
        name = name.trim(),
        outputMode = settings.outputMode.name,
        subBassBoostDb = settings.subBassBoostDb,
        lowPassCutoffHz = settings.lowPassCutoffHz,
        overdriveIntensity = settings.overdriveIntensity,
        keepAlive15HzEnabled = settings.keepAlive15HzEnabled,
        keepAliveAmplitude = settings.keepAliveAmplitude,
        ttsPitch = settings.ttsPitch,
        ttsRate = settings.ttsRate,
        arrivalRadiusMeters = settings.arrivalRadiusMeters,
        departureRadiusMeters = settings.departureRadiusMeters,
      )
  }
}
