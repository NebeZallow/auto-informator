package com.example.data.presets

import com.example.data.local.backup.PresetJsonSerializer
import com.example.data.local.db.DspPresetDao
import com.example.data.local.db.DspPresetEntity
import com.example.data.logging.AppLogger
import com.example.domain.model.DspOutputMode
import com.example.domain.model.DspSettings
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

interface PresetRepository {
  fun observePresets(): Flow<List<DspPresetEntity>>
  suspend fun ensureDefaultPresets()
  suspend fun savePreset(name: String, settings: DspSettings)
  suspend fun deletePreset(id: Long)
  suspend fun exportPresetsToJson(): String
  suspend fun importPresetsFromJson(json: String): Int
}

@Singleton
class PresetRepositoryImpl @Inject constructor(
  private val dao: DspPresetDao,
  private val serializer: PresetJsonSerializer,
  private val logger: AppLogger,
) : PresetRepository {

  override fun observePresets(): Flow<List<DspPresetEntity>> = dao.observeAllPresets()

  override suspend fun ensureDefaultPresets() {
    if (dao.countPresets() > 0) return
    val defaults = listOf(
      DspPresetEntity(
        name = "Edifier T5 + JBL Flip 5 • Только Басс",
        outputMode = DspOutputMode.BASS_ONLY.name,
        subBassBoostDb = 18.0f,
        lowPassCutoffHz = 88.0f,
        overdriveIntensity = 0.55f,
        keepAlive15HzEnabled = true,
        keepAliveAmplitude = 0.010f,
        ttsPitch = 0.68f,
        ttsRate = 0.90f,
        arrivalRadiusMeters = 38.0f,
        departureRadiusMeters = 50.0f,
      ),
      DspPresetEntity(
        name = "Салон автобуса • Полный диапазон + Sub",
        outputMode = DspOutputMode.FULL_RANGE.name,
        subBassBoostDb = 14.0f,
        lowPassCutoffHz = 94.0f,
        overdriveIntensity = 0.30f,
        keepAlive15HzEnabled = true,
        keepAliveAmplitude = 0.008f,
        ttsPitch = 0.74f,
        ttsRate = 0.93f,
        arrivalRadiusMeters = 38.0f,
        departureRadiusMeters = 50.0f,
      ),
      DspPresetEntity(
        name = "Экстрим Sub-Bass 0–82 Гц (Зуд обшивки)",
        outputMode = DspOutputMode.BASS_ONLY.name,
        subBassBoostDb = 22.0f,
        lowPassCutoffHz = 82.0f,
        overdriveIntensity = 0.78f,
        keepAlive15HzEnabled = true,
        keepAliveAmplitude = 0.012f,
        ttsPitch = 0.62f,
        ttsRate = 0.88f,
        arrivalRadiusMeters = 35.0f,
        departureRadiusMeters = 50.0f,
      ),
    )
    dao.insertPresets(defaults)
    logger.info("Presets", "Создано ${defaults.size} стартовых студийных пресетов в Room")
  }

  override suspend fun savePreset(name: String, settings: DspSettings) {
    val cleanName = name.trim().ifBlank { "Пресет ${System.currentTimeMillis() % 10000}" }
    dao.insertPreset(DspPresetEntity.fromSettings(cleanName, settings))
    logger.info("Presets", "Сохранён пресет в Room: «$cleanName»")
  }

  override suspend fun deletePreset(id: Long) {
    dao.deletePresetById(id)
    logger.info("Presets", "Удалён пресет id=$id")
  }

  override suspend fun exportPresetsToJson(): String {
    val all = dao.getAllPresetsOnce()
    val json = serializer.serialize(all)
    logger.info("Backup", "Экспортировано пресетов в JSON: ${all.size}")
    return json
  }

  override suspend fun importPresetsFromJson(json: String): Int {
    val imported = serializer.deserialize(json)
    if (imported.isNotEmpty()) {
      dao.insertPresets(imported)
    }
    logger.info("Backup", "Импортировано пресетов из JSON: ${imported.size}")
    return imported.size
  }
}
