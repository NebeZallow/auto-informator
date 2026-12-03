package com.example.data.local.backup

import com.example.data.local.db.DspPresetEntity
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import javax.inject.Inject
import javax.inject.Singleton

@JsonClass(generateAdapter = true)
data class PresetBackupItem(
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
  val createdAtMillis: Long,
)

@JsonClass(generateAdapter = true)
data class PresetBackupEnvelope(
  val schemaVersion: Int = 1,
  val appName: String = "Киров Автоинформатор",
  val exportedAtMillis: Long = System.currentTimeMillis(),
  val presets: List<PresetBackupItem>,
)

@Singleton
class PresetJsonSerializer @Inject constructor(
  moshi: Moshi,
) {
  private val adapter = moshi.adapter(PresetBackupEnvelope::class.java).indent("  ")

  fun serialize(presets: List<DspPresetEntity>): String {
    val items =
      presets.map { entity ->
        PresetBackupItem(
          name = entity.name,
          outputMode = entity.outputMode,
          subBassBoostDb = entity.subBassBoostDb,
          lowPassCutoffHz = entity.lowPassCutoffHz,
          overdriveIntensity = entity.overdriveIntensity,
          keepAlive15HzEnabled = entity.keepAlive15HzEnabled,
          keepAliveAmplitude = entity.keepAliveAmplitude,
          ttsPitch = entity.ttsPitch,
          ttsRate = entity.ttsRate,
          arrivalRadiusMeters = entity.arrivalRadiusMeters,
          departureRadiusMeters = entity.departureRadiusMeters,
          createdAtMillis = entity.createdAtMillis,
        )
      }
    return adapter.toJson(PresetBackupEnvelope(presets = items))
  }

  fun deserialize(json: String): List<DspPresetEntity> {
    val envelope = adapter.fromJson(json)
      ?: throw IllegalArgumentException("Некорректная структура JSON-резервной копии")
    return envelope.presets.map { item ->
      DspPresetEntity(
        name = item.name.ifBlank { "Импортированный пресет" },
        outputMode = item.outputMode,
        subBassBoostDb = item.subBassBoostDb.coerceIn(0f, 24f),
        lowPassCutoffHz = item.lowPassCutoffHz.coerceIn(80f, 100f),
        overdriveIntensity = item.overdriveIntensity.coerceIn(0f, 1f),
        keepAlive15HzEnabled = item.keepAlive15HzEnabled,
        keepAliveAmplitude = item.keepAliveAmplitude.coerceIn(0.001f, 0.05f),
        ttsPitch = item.ttsPitch.coerceIn(0.5f, 1.3f),
        ttsRate = item.ttsRate.coerceIn(0.6f, 1.3f),
        arrivalRadiusMeters = item.arrivalRadiusMeters.coerceIn(25f, 50f),
        departureRadiusMeters = item.departureRadiusMeters.coerceIn(45f, 100f),
        createdAtMillis = item.createdAtMillis,
      )
    }
  }
}
