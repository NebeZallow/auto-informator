package com.example.service

import com.example.audio.SubBassAudioEngine
import com.example.data.local.prefs.DspPreferencesDataSource
import com.example.data.logging.AppLogger
import com.example.data.remote.CdsApiConfig
import com.example.data.transit.TransitRepository
import com.example.domain.geofence.GeofenceEngine
import com.example.domain.model.BusStop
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
  private var schemeLoadJob: Job? = null
  private var refreshVehiclesJob: Job? = null
  private var activeRoutesJob: Job? = null
  private var activeForwardStops: List<BusStop> = emptyList()
  private var activeReverseStops: List<BusStop> = emptyList()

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
    val immediateRoutes = transitRepository.getRoutes(type)
    _availableRoutes.value = immediateRoutes
    val defaultRoute = immediateRoutes.firstOrNull { it.number == "21" } ?: immediateRoutes.firstOrNull()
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
    activeRoutesJob?.cancel()
    activeRoutesJob =
      scope.launch {
        val liveMerged = transitRepository.loadActiveRoutes(type, _telemetry.value.isEmulationMode)
        if (isActive && liveMerged.isNotEmpty() && _telemetry.value.selectedType == type) {
          _availableRoutes.value = liveMerged
        }
      }
    logger.info("Transit", "Выбран тип транспорта: ${type.labelRu}")
  }

  fun selectRoute(route: TransitRoute) {
    activeForwardStops = route.stops
    activeReverseStops = route.stops.reversed().mapIndexed { i, s -> s.copy(orderIndex = i) }
    geofenceEngine.reset(activeForwardStops, activeReverseStops)

    _telemetry.update {
      it.copy(
        selectedRoute = route,
        currentStop = activeForwardStops.firstOrNull(),
        nextStop = activeForwardStops.getOrNull(1) ?: activeForwardStops.firstOrNull(),
        stopSchemeSource = "Загрузка схемы...",
        errorMessage = null,
      )
    }

    if (_telemetry.value.isEmulationMode) {
      transitRepository.resetEmulation(route)
    }

    schemeLoadJob?.cancel()
    schemeLoadJob =
      scope.launch {
        val scheme = transitRepository.loadRouteStopScheme(route)
        if (isActive && _telemetry.value.selectedRoute?.id == route.id) {
          activeForwardStops = scheme.forwardStops
          activeReverseStops = scheme.reverseStops
          geofenceEngine.reset(activeForwardStops, activeReverseStops)
          _telemetry.update {
            it.copy(
              selectedRoute = route.copy(stops = scheme.forwardStops),
              currentStop = scheme.forwardStops.firstOrNull(),
              nextStop = scheme.forwardStops.getOrNull(1) ?: scheme.forwardStops.firstOrNull(),
              stopSchemeSource = scheme.sourceLabel,
            )
          }
        }
      }

    refreshVehiclesOnLine()
    logger.info("Transit", "Выбран маршрут №${route.number}: ${route.title}")
  }

  fun selectVehicle(vehicle: VehicleUnit) {
    _telemetry.update {
      it.copy(
        selectedVehicle = vehicle,
        speedKmh = vehicle.speedKmh,
        headingDeg = vehicle.headingDeg,
      )
    }
    logger.info("Transit", "Выбран борт: ${vehicle.boardNumber} (азимут ${vehicle.headingDeg.toInt()}°)")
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
      geofenceEngine.reset(activeForwardStops.ifEmpty { currentRoute.stops }, activeReverseStops)
    }
    refreshVehiclesOnLine()
    logger.info(
      "Mode",
      if (enabled) "Включён режим эмуляции маршрута Кирова (тест дома)" else "Включён реальный API ЦДС ГПТ (m.cdsvyatka.com)",
    )
  }

  fun refreshVehiclesOnLine() {
    val state = _telemetry.value
    val route = state.selectedRoute ?: return
    val expectedEmulation = state.isEmulationMode

    refreshVehiclesJob?.cancel()
    refreshVehiclesJob =
      scope.launch {
        if (!expectedEmulation) {
          _telemetry.update { it.copy(connectionStatus = ConnectionStatus.CONNECTING) }
        }
        val result = transitRepository.fetchVehiclesOnLine(route, expectedEmulation)
        if (!isActive ||
          _telemetry.value.selectedRoute?.id != route.id ||
          _telemetry.value.isEmulationMode != expectedEmulation
        ) {
          return@launch
        }
        val vehicles = result.vehicles
        _availableVehicles.value = vehicles
        val currentSelected = _telemetry.value.selectedVehicle
        val keptOrFirst =
          vehicles.firstOrNull { it.id == currentSelected?.id } ?: vehicles.firstOrNull()
        _telemetry.update {
          it.copy(
            selectedVehicle = keptOrFirst,
            errorMessage = if (result.isEmptyLine) null else result.statusMessage,
            lastAnnouncementText = if (result.isEmptyLine) (result.statusMessage ?: it.lastAnnouncementText) else it.lastAnnouncementText,
            connectionStatus =
              when {
                expectedEmulation && it.isTracking -> ConnectionStatus.EMULATION
                result.isEmptyLine -> ConnectionStatus.EMPTY_LINE
                result.isLiveCds -> ConnectionStatus.ONLINE_CDS
                result.statusMessage != null -> ConnectionStatus.ERROR_FALLBACK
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
        ?: if (state.isEmulationMode) transitRepository.getSimulatedVehicles(route).firstOrNull() else null

    val fwd = activeForwardStops.ifEmpty { route.stops }
    val rev = activeReverseStops.ifEmpty { fwd.reversed().mapIndexed { i, s -> s.copy(orderIndex = i) } }
    if (state.isEmulationMode) {
      transitRepository.resetEmulation(route.copy(stops = fwd))
    }
    geofenceEngine.reset(fwd, rev)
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
    logger.info(
      "Tracking",
      "Старт мониторинга: №${route.number} (${initialVehicle?.boardNumber ?: "поиск борта на линии..."})",
    )

    trackingJob =
      scope.launch {
        var trackedVehicle = initialVehicle
        while (isActive) {
          val curState = _telemetry.value
          val activeRoute = curState.selectedRoute ?: break
          val activeVehicle = curState.selectedVehicle ?: trackedVehicle

          if (curState.isEmulationMode) {
            val simVehicle = activeVehicle ?: transitRepository.getSimulatedVehicles(activeRoute).first()
            trackedVehicle = transitRepository.stepEmulation(activeRoute.copy(stops = fwd), simVehicle)
            evaluateAndUpdate(
              route = activeRoute,
              vehicle = trackedVehicle,
              status = ConnectionStatus.EMULATION,
              error = null,
              isLiveMode = false,
            )
            delay(1_500L)
          } else {
            val result = transitRepository.fetchVehiclesOnLine(activeRoute, emulationMode = false)
            if (result.vehicles.isNotEmpty()) {
              _availableVehicles.value = result.vehicles
              val matched =
                if (activeVehicle != null) {
                  result.vehicles.firstOrNull {
                    it.id == activeVehicle.id || it.boardNumber == activeVehicle.boardNumber
                  } ?: result.vehicles.first()
                } else {
                  result.vehicles.first()
                }
              trackedVehicle = matched
              evaluateAndUpdate(
                route = activeRoute,
                vehicle = matched,
                status = ConnectionStatus.ONLINE_CDS,
                error = null,
                isLiveMode = true,
              )
            } else {
              _telemetry.update {
                it.copy(
                  connectionStatus =
                    if (result.isEmptyLine) ConnectionStatus.EMPTY_LINE else ConnectionStatus.ERROR_FALLBACK,
                  errorMessage =
                    if (result.isEmptyLine) null else (result.statusMessage ?: "Нет активных машин на маршруте №${activeRoute.number}"),
                  lastAnnouncementText =
                    if (result.isEmptyLine) {
                      result.statusMessage ?: "На маршруте №${activeRoute.number} сейчас 0 активных бортов (рейсы завершены)"
                    } else {
                      it.lastAnnouncementText
                    },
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
    isLiveMode: Boolean,
  ) {
    val cfg = _dspSettings.value
    val eval =
      geofenceEngine.evaluate(
        vehicleLat = vehicle.latitude,
        vehicleLon = vehicle.longitude,
        headingDeg = vehicle.headingDeg,
        speedKmh = vehicle.speedKmh,
        arrivalRadiusMeters = cfg.arrivalRadiusMeters.toDouble(),
        departureRadiusMeters = cfg.departureRadiusMeters.toDouble(),
        alignByAzimuth = isLiveMode,
      )

    if (eval != null && isLiveMode) {
      logger.net(
        "GPS",
        "${vehicle.boardNumber}: (${String.format("%.5f", vehicle.latitude)}, ${String.format("%.5f", vehicle.longitude)}) " +
          "${vehicle.speedKmh.toInt()} км/ч азимут ${vehicle.headingDeg.toInt()}° -> до «${eval.currentStop.name}»: ${eval.distanceMeters.toInt()} м",
      )
    }

    if (eval?.announcement != null) {
      val event = eval.announcement
      logger.geo(
        "Geofence",
        "${eval.direction.labelRu} • ${eval.phase.labelRu}: ${event.spokenText} (${eval.distanceMeters.toInt()} м)",
      )
      audioEngine.announceEvent(event, cfg)
    }

    _telemetry.update { prev ->
      prev.copy(
        selectedVehicle = vehicle,
        connectionStatus = status,
        activeDirection = eval?.direction ?: prev.activeDirection,
        currentStop = eval?.currentStop ?: prev.currentStop ?: route.stops.firstOrNull(),
        nextStop = eval?.nextStop ?: prev.nextStop,
        distanceToTargetMeters = eval?.distanceMeters ?: prev.distanceToTargetMeters,
        speedKmh = vehicle.speedKmh,
        headingDeg = vehicle.headingDeg,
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
