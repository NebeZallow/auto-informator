package com.example.ui.viewmodel

import com.example.audio.SubBassAudioEngine
import com.example.audio.decode.SafAudioMatcher
import com.example.data.local.db.DspPresetEntity
import com.example.data.logging.AppLogger
import com.example.data.logging.LogEntry
import com.example.data.presets.PresetRepository
import com.example.domain.model.DspSettings
import com.example.domain.model.TrackingTelemetry
import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import com.example.service.TrackingServiceLauncher
import com.example.service.TransitTrackingController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import javax.inject.Inject

data class MainUiState(
  val telemetry: TrackingTelemetry = TrackingTelemetry(),
  val routes: List<TransitRoute> = emptyList(),
  val vehicles: List<VehicleUnit> = emptyList(),
  val dspSettings: DspSettings = DspSettings(),
  val presets: List<DspPresetEntity> = emptyList(),
  val logs: List<LogEntry> = emptyList(),
  val subBassMeter: Float = 0f,
  val isSpeaking: Boolean = false,
  val safAudioFilesCount: Int = 0,
  val snackbarMessage: String? = null,
)

@HiltViewModel
class MainTransitViewModel @Inject constructor(
  private val controller: TransitTrackingController,
  private val presetRepository: PresetRepository,
  private val audioEngine: SubBassAudioEngine,
  private val safAudioMatcher: SafAudioMatcher,
  private val serviceLauncher: TrackingServiceLauncher,
  private val logger: AppLogger,
) : ViewModel() {

  private val snackbarFlow = MutableStateFlow<String?>(null)
  private val safCountFlow = MutableStateFlow(0)

  val uiState: StateFlow<MainUiState> =
    combine(
      controller.telemetry,
      controller.availableRoutes,
      controller.availableVehicles,
      controller.dspSettings,
      presetRepository.observePresets(),
      logger.logs,
      audioEngine.subBassMeter,
      audioEngine.isSpeaking,
      safCountFlow,
      snackbarFlow,
    ) { values ->
      val telemetry = values[0] as TrackingTelemetry
      @Suppress("UNCHECKED_CAST")
      val routes = values[1] as List<TransitRoute>
      @Suppress("UNCHECKED_CAST")
      val vehicles = values[2] as List<VehicleUnit>
      val dsp = values[3] as DspSettings
      @Suppress("UNCHECKED_CAST")
      val presets = values[4] as List<DspPresetEntity>
      @Suppress("UNCHECKED_CAST")
      val logs = values[5] as List<LogEntry>
      val meter = values[6] as Float
      val speaking = values[7] as Boolean
      val safCount = values[8] as Int
      val snack = values[9] as String?

      MainUiState(
        telemetry = telemetry,
        routes = routes,
        vehicles = vehicles,
        dspSettings = dsp,
        presets = presets,
        logs = logs,
        subBassMeter = meter,
        isSpeaking = speaking,
        safAudioFilesCount = safCount,
        snackbarMessage = snack,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = MainUiState(),
    )

  init {
    viewModelScope.launch {
      presetRepository.ensureDefaultPresets()
    }
    viewModelScope.launch {
      controller.dspSettings.collect { settings ->
        safCountFlow.value = safAudioMatcher.countAudioFiles(settings.customAudioFolderUri)
      }
    }
  }

  fun selectTransportType(type: TransportType) = controller.selectTransportType(type)

  fun selectRoute(route: TransitRoute) = controller.selectRoute(route)

  fun selectVehicle(vehicle: VehicleUnit) = controller.selectVehicle(vehicle)

  fun setEmulationMode(enabled: Boolean) = controller.setEmulationMode(enabled)

  fun refreshVehicles() = controller.refreshVehiclesOnLine()

  fun startTracking() {
    serviceLauncher.startForegroundTracking()
  }

  fun stopTracking() {
    serviceLauncher.stopForegroundTracking()
    controller.stopTrackingLoop()
  }

  fun toggleOutputMode() = controller.toggleOutputMode()

  fun updateSubBassBoost(db: Float) {
    controller.updateDspSettings { it.copy(subBassBoostDb = db.coerceIn(0f, 24f)) }
  }

  fun updateLowPassCutoff(hz: Float) {
    controller.updateDspSettings { it.copy(lowPassCutoffHz = hz.coerceIn(80f, 100f)) }
  }

  fun updateOverdrive(intensity: Float) {
    controller.updateDspSettings { it.copy(overdriveIntensity = intensity.coerceIn(0f, 1f)) }
  }

  fun setKeepAlive15Hz(enabled: Boolean) {
    controller.updateDspSettings { it.copy(keepAlive15HzEnabled = enabled) }
    logger.dsp("KeepAlive", "Сигнал 15 Гц (JBL Flip 5): ${if (enabled) "ВКЛ" else "ВЫКЛ"}")
  }

  fun updateTtsPitch(pitch: Float) {
    controller.updateDspSettings { it.copy(ttsPitch = pitch.coerceIn(0.5f, 1.2f)) }
  }

  fun updateTtsRate(rate: Float) {
    controller.updateDspSettings { it.copy(ttsRate = rate.coerceIn(0.7f, 1.2f)) }
  }

  fun testAnnouncement() = controller.testAnnouncement()

  fun setCustomAudioFolderUri(uriString: String?) {
    controller.updateDspSettings { it.copy(customAudioFolderUri = uriString) }
    val count = safAudioMatcher.countAudioFiles(uriString)
    safCountFlow.value = count
    val msg =
      if (uriString != null) {
        "Папка SAF подключена: найдено $count аудиофайл(ов)"
      } else {
        "Папка SAF отключена, используется встроенный TTS"
      }
    logger.info("SAF", msg)
    snackbarFlow.value = msg
  }

  fun savePreset(name: String) {
    viewModelScope.launch {
      presetRepository.savePreset(name, controller.dspSettings.value)
      snackbarFlow.value = "Пресет «${name.ifBlank { "Новый" }}» сохранён"
    }
  }

  fun applyPreset(preset: DspPresetEntity) {
    val existingFolder = controller.dspSettings.value.customAudioFolderUri
    val restored = preset.toDspSettings(existingFolder)
    controller.updateDspSettings { restored }
    logger.dsp("Preset", "Применён пресет: «${preset.name}»")
    snackbarFlow.value = "Применён пресет: ${preset.name}"
  }

  fun deletePreset(id: Long) {
    viewModelScope.launch {
      presetRepository.deletePreset(id)
      snackbarFlow.value = "Пресет удалён"
    }
  }

  suspend fun buildBackupJson(): String = presetRepository.exportPresetsToJson()

  fun importBackupJson(json: String) {
    viewModelScope.launch {
      runCatching { presetRepository.importPresetsFromJson(json) }
        .onSuccess { count ->
          snackbarFlow.value = "Импортировано пресетов: $count"
        }
        .onFailure { err ->
          logger.error("Backup", "Ошибка импорта JSON", err)
          snackbarFlow.value = "Ошибка чтения JSON: ${err.message}"
        }
    }
  }

  fun notifyMessage(message: String) {
    snackbarFlow.value = message
  }

  fun clearSnackbar() {
    snackbarFlow.value = null
  }

  fun clearLogs() = logger.clear()
}
