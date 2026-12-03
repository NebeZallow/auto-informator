package com.example.service

import com.example.audio.SubBassAudioEngine
import com.example.data.local.prefs.DspPreferencesDataSource
import com.example.data.logging.AppLogger
import com.example.data.remote.CdsApiConfig
import com.example.data.transit.TransitRepository
import com.example.domain.geofence.GeofenceEngine
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.DspOutputMode
import com.example.domain.model.DspSettings
import com.example.domain.model.GeofencePhase
import com.example.domain.model.TrackingTelemetry
import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Центральный координатор отслеживания, геозон и DSP-аудиопотока.
 * Связывает [TransitTrackingService] (фоновая работа при выключенном экране) и UI ViewModel.
 */
@Singleton
class TransitTrackingController @Inject constructor(
  private val transitRepository: TransitRepository,
  private val geofenceEngine: GeofenceEngine,
  private val audioEngine: SubBassAudioEngine,
  private val preferencesDataSource: DspPreferencesDataSource,
  private val logger: AppLogger,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val _telemetry = MutableStateFlow(TrackingTelemetry())
  val telemetry: StateFlow<TrackingTelemetry> = _telemetry.asStateFlow()

  private val _availableRoutes = MutableStateFlow<List<TransitRoute>>(emptyList())
  val availableRoutes: StateFlow<List<TransitRoute>> = _availableRoutes.asStateFlow()

  private val _availableVehicles = MutableStateFlow<List<VehicleUnit>>(emptyList())
  val availableVehicles: StateFlow<List<VehicleUnit>> = _availableVehicles.asStateFlow()

  private val _dspSettings = MutableStateFlow(DspSettings())
  val dspSettings: StateFlow<DspSettings> = _dspSettings.asStateFlow()

  private var trackingJob: Job? = null

  init {
    scope.launch {
      preferencesDataSource.settingsFlow.collect { saved ->
        _dspSettings.value = saved
        audioEngine.updateSettings(saved)
      }
    }
    selectTransportType(TransportType.BUS)
  }

  fun selectTransportType(type: TransportType) {
    val routes = transitRepository.getRoutes(type)
    _availableRoutes.value = routes
    val defaultRoute = routes.firstOrNull()
    _telemetry.update {
      it.copy(
        selectedType = type,
        selectedRoute = defaultRoute,
        errorMessage = null,
      )
    }
    if (defaultRoute != null) {
      selectRoute(defaultRoute)
    }
    logger.info("Transit", "Выбран тип транспорта: ${type.labelRu}")
  }

  fun selectRoute(route: TransitRoute) {
    _telemetry.update {
      it.copy(
        selectedRoute = route,
        currentStop = route.stops.firstOrNull(),
        nextStop = route.stops.getOrNull(1) ?: route.stops.firstOrNull(),
        errorMessage = null,
      )
    }
    geofenceEngine.reset(route.stops)
    if (_telemetry.value.isEmulationMode) {
      transitRepository.resetEmulation(route)
    }
    refreshVehiclesOnLine()
    logger.info("Transit", "Выбран маршрут №${route.number}: ${route.title}")
  }

  fun selectVehicle(vehicle: VehicleUnit) {
    _telemetry.update {
      it.copy(
        selectedVehicle = vehicle,
        speedKmh = vehicle.speedKmh,
      )
    }
    logger.info("Transit", "Выбран борт: ${vehicle.boardNumber}")
  }

  fun setEmulationMode(enabled: Boolean) {
    val currentRoute = _telemetry.value.selectedRoute
    _telemetry.update {
      it.copy(
        isEmulationMode = enabled,
        connectionStatus =
          if (it.isTracking) {
            if (enabled) ConnectionStatus.EMULATION else ConnectionStatus.CONNECTING
          } else {
            ConnectionStatus.DISCONNECTED
          },
        errorMessage = null,
      )
    }
    if (enabled && currentRoute != null) {
      transitRepository.resetEmulation(currentRoute)
      geofenceEngine.reset(currentRoute.stops)
    }
    refreshVehiclesOnLine()
    logger.info("Mode", if (enabled) "Включён режим эмуляции маршрута Кирова" else "Включён онлайн-опрос ЦДС Вятка")
  }

  fun refreshVehiclesOnLine() {
    val state = _telemetry.value
    val route = state.selectedRoute ?: return
    scope.launch {
      if (!state.isEmulationMode) {
        _telemetry.update { it.copy(connectionStatus = ConnectionStatus.CONNECTING) }
      }
      val result = transitRepository.fetchVehiclesOnLine(route, state.isEmulationMode)
      val vehicles = result.vehicles
      _availableVehicles.value = vehicles
      val currentSelected = state.selectedVehicle
      val keptOrFirst =
        vehicles.firstOrNull { it.id == currentSelected?.id } ?: vehicles.firstOrNull()
      _telemetry.update {
        it.copy(
          selectedVehicle = keptOrFirst,
          errorMessage = result.errorMessage,
          connectionStatus =
            when {
              state.isEmulationMode && it.isTracking -> ConnectionStatus.EMULATION
              result.isLiveCds -> ConnectionStatus.ONLINE_CDS
              result.errorMessage != null -> ConnectionStatus.ERROR_FALLBACK
              else -> it.connectionStatus
            },
        )
      }
    }
  }

  fun startTrackingLoop() {
    if (trackingJob?.isActive == true) return
    val state = _telemetry.value
    val route = state.selectedRoute ?: return
    val initialVehicle =
      state.selectedVehicle
        ?: transitRepository.getSimulatedVehicles(route).firstOrNull()
        ?: return

    if (state.isEmulationMode) {
      transitRepository.resetEmulation(route)
    }
    geofenceEngine.reset(route.stops)
    audioEngine.updateSettings(_dspSettings.value)
    audioEngine.startStream()

    _telemetry.update {
      it.copy(
        isTracking = true,
        selectedVehicle = initialVehicle,
        connectionStatus =
          if (it.isEmulationMode) ConnectionStatus.EMULATION else ConnectionStatus.CONNECTING,
        geofencePhase = GeofencePhase.APPROACHING,
        errorMessage = null,
      )
    }
    logger.info("Tracking", "Запущен мониторинг маршрута №${route.number} (${initialVehicle.boardNumber})")

    trackingJob =
      scope.launch {
        var trackedVehicle = initialVehicle
        while (isActive) {
          val curState = _telemetry.value
          val activeRoute = curState.selectedRoute ?: break
          val activeVehicle = curState.selectedVehicle ?: trackedVehicle

          if (curState.isEmulationMode) {
            trackedVehicle = transitRepository.stepEmulation(activeRoute, activeVehicle)
            evaluateAndUpdate(
              route = activeRoute,
              vehicle = trackedVehicle,
              status = ConnectionStatus.EMULATION,
              error = null,
            )
            delay(1_500L)
          } else {
            val result = transitRepository.fetchVehiclesOnLine(activeRoute, emulationMode = false)
            if (result.vehicles.isNotEmpty()) {
              _availableVehicles.value = result.vehicles
              val matched =
                result.vehicles.firstOrNull { it.id == activeVehicle.id }
                  ?: result.vehicles.first()
              trackedVehicle = matched
              evaluateAndUpdate(
                route = activeRoute,
                vehicle = matched,
                status = ConnectionStatus.ONLINE_CDS,
                error = null,
              )
            } else {
              _telemetry.update {
                it.copy(
                  connectionStatus = ConnectionStatus.ERROR_FALLBACK,
                  errorMessage = result.errorMessage ?: "Нет активных машин на линии ЦДС",
                )
              }
            }
            delay(CdsApiConfig.POLL_INTERVAL_MS)
          }
        }
      }
  }

  private fun evaluateAndUpdate(
    route: TransitRoute,
    vehicle: VehicleUnit,
    status: ConnectionStatus,
    error: String?,
  ) {
    val cfg = _dspSettings.value
    val eval =
      geofenceEngine.evaluate(
        vehicleLat = vehicle.latitude,
        vehicleLon = vehicle.longitude,
        arrivalRadiusMeters = cfg.arrivalRadiusMeters.toDouble(),
        departureRadiusMeters = cfg.departureRadiusMeters.toDouble(),
      )

    if (eval?.announcement != null) {
      val event = eval.announcement
      logger.geo(
        "Geofence",
        "${eval.phase.labelRu}: ${event.spokenText} (dist=${eval.distanceMeters.toInt()}м)",
      )
      audioEngine.announceEvent(event, cfg)
    }

    _telemetry.update { prev ->
      prev.copy(
        selectedVehicle = vehicle,
        connectionStatus = status,
        currentStop = eval?.currentStop ?: prev.currentStop ?: route.stops.firstOrNull(),
        nextStop = eval?.nextStop ?: prev.nextStop,
        distanceToTargetMeters = eval?.distanceMeters ?: prev.distanceToTargetMeters,
        speedKmh = vehicle.speedKmh,
        geofencePhase = eval?.phase ?: prev.geofencePhase,
        lastAnnouncementText = eval?.announcement?.spokenText ?: prev.lastAnnouncementText,
        lastUpdatedMillis = System.currentTimeMillis(),
        errorMessage = error,
      )
    }
  }

  fun stopTrackingLoop() {
    trackingJob?.cancel()
    trackingJob = null
    audioEngine.stopStream()
    _telemetry.update {
      it.copy(
        isTracking = false,
        connectionStatus = ConnectionStatus.DISCONNECTED,
        geofencePhase = GeofencePhase.IDLE,
        speedKmh = 0.0,
      )
    }
    logger.info("Tracking", "Мониторинг и аудиодвижок остановлены")
  }

  fun updateDspSettings(transform: (DspSettings) -> DspSettings) {
    val updated = transform(_dspSettings.value)
    _dspSettings.value = updated
    audioEngine.updateSettings(updated)
    scope.launch {
      preferencesDataSource.saveSettings(updated)
    }
  }

  fun toggleOutputMode() {
    updateDspSettings { cur ->
      val next =
        if (cur.outputMode == DspOutputMode.BASS_ONLY) {
          DspOutputMode.FULL_RANGE
        } else {
          DspOutputMode.BASS_ONLY
        }
      logger.dsp("Mode", "Переключён режим DSP: ${next.fullLabel}")
      cur.copy(outputMode = next)
    }
  }

  fun testAnnouncement() {
    val cfg = _dspSettings.value
    _telemetry.update {
      it.copy(lastAnnouncementText = "Тест: Следующая остановка — Театральная площадь")
    }
    audioEngine.playTestAnnouncement(cfg)
    logger.dsp("Test", "Запущен тест объявления и вибрации сабвуфера")
  }
}
