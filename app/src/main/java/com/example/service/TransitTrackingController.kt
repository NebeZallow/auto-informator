package com.example.service

import com.example.audio.SubBassAudioEngine
import com.example.data.local.prefs.DspPreferencesDataSource
import com.example.data.logging.AppLogger
import com.example.data.remote.BustimeApiConfig
import com.example.data.transit.TransitRepository
import com.example.domain.geofence.GeofenceEngine
import com.example.domain.geofence.HaversineCalculator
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
        val liveMerged = transitRepository.loadActiveRoutes(type)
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

    schemeLoadJob?.cancel()
    schemeLoadJob =
      scope.launch {
        val scheme = transitRepository.loadRouteStopScheme(route)
        if (isActive && _telemetry.value.selectedRoute?.id == route.id) {
          activeForwardStops = scheme.forwardStops
          activeReverseStops = scheme.reverseStops
          geofenceEngine.reset(activeForwardStops, activeReverseStops)
          val updatedRoute = route.copy(stops = scheme.forwardStops)
          _telemetry.update {
            it.copy(
              selectedRoute = updatedRoute,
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
    logger.info(
      "Transit",
      "Выбран борт: ${vehicle.boardNumber} (${String.format("%.5f", vehicle.latitude)}, ${String.format("%.5f", vehicle.longitude)}, азимут ${vehicle.headingDeg.toInt()}°)",
    )
  }

  /**
   * Автоматически выбирает ближайший к текущей/целевой остановке активный борт
   * (или первый активный на линии, если координаты остановок ещё не заданы).
   */
  fun autoSelectNearestOrFirstVehicle() {
    val route = _telemetry.value.selectedRoute ?: return
    val currentList = _availableVehicles.value
    if (currentList.isNotEmpty()) {
      val chosen = pickNearestOrFirst(currentList)
      if (chosen != null) {
        selectVehicle(chosen)
        logAutoSelection(chosen)
      }
      return
    }

    refreshVehiclesJob?.cancel()
    refreshVehiclesJob =
      scope.launch {
        _telemetry.update { it.copy(connectionStatus = ConnectionStatus.CONNECTING) }
        val result = transitRepository.fetchVehiclesOnLine(route)
        if (!isActive || _telemetry.value.selectedRoute?.id != route.id) {
          return@launch
        }
        val vehicles = result.vehicles
        _availableVehicles.value = vehicles
        val chosen = pickNearestOrFirst(vehicles)
        _telemetry.update {
          it.copy(
            selectedVehicle = chosen,
            speedKmh = chosen?.speedKmh ?: 0.0,
            headingDeg = chosen?.headingDeg ?: it.headingDeg,
            errorMessage = if (result.isEmptyLine) null else result.statusMessage,
            lastAnnouncementText =
              if (result.isEmptyLine) (result.statusMessage ?: it.lastAnnouncementText) else it.lastAnnouncementText,
            connectionStatus =
              when {
                result.isEmptyLine -> ConnectionStatus.EMPTY_LINE
                result.isLiveCds -> ConnectionStatus.ONLINE_CDS
                result.statusMessage != null -> ConnectionStatus.ERROR_FALLBACK
                else -> it.connectionStatus
              },
          )
        }
        if (chosen != null) {
          logAutoSelection(chosen)
        }
      }
  }

  private fun pickNearestOrFirst(vehicles: List<VehicleUnit>): VehicleUnit? {
    if (vehicles.isEmpty()) return null
    val refStop = _telemetry.value.currentStop ?: activeForwardStops.firstOrNull()
    return if (refStop != null) {
      vehicles.minByOrNull { v ->
        HaversineCalculator.distanceMeters(
          v.latitude,
          v.longitude,
          refStop.latitude,
          refStop.longitude,
        )
      }
    } else {
      vehicles.firstOrNull()
    }
  }

  private fun logAutoSelection(vehicle: VehicleUnit) {
    val refStop = _telemetry.value.currentStop ?: activeForwardStops.firstOrNull()
    if (refStop != null) {
      val dist = HaversineCalculator.distanceMeters(
        vehicle.latitude,
        vehicle.longitude,
        refStop.latitude,
        refStop.longitude,
      )
      logger.geo(
        "Transit/Auto",
        "Автовыбор борта: ${vehicle.boardNumber} (${dist.toInt()} м до «${refStop.name}»)",
      )
    } else {
      logger.geo("Transit/Auto", "Автовыбор первого борта на линии: ${vehicle.boardNumber}")
    }
  }

  fun refreshVehiclesOnLine() {
    val route = _telemetry.value.selectedRoute ?: return

    refreshVehiclesJob?.cancel()
    refreshVehiclesJob =
      scope.launch {
        _telemetry.update { it.copy(connectionStatus = ConnectionStatus.CONNECTING) }
        val result = transitRepository.fetchVehiclesOnLine(route)
        if (!isActive || _telemetry.value.selectedRoute?.id != route.id) {
          return@launch
        }
        val vehicles = result.vehicles
        _availableVehicles.value = vehicles
        val currentSelected = _telemetry.value.selectedVehicle
        val keptOrNearest =
          vehicles.firstOrNull { it.id == currentSelected?.id } ?: pickNearestOrFirst(vehicles)
        _telemetry.update {
          it.copy(
            selectedVehicle = keptOrNearest,
            speedKmh = keptOrNearest?.speedKmh ?: 0.0,
            headingDeg = keptOrNearest?.headingDeg ?: it.headingDeg,
            errorMessage = if (result.isEmptyLine) null else result.statusMessage,
            lastAnnouncementText =
              if (result.isEmptyLine) (result.statusMessage ?: it.lastAnnouncementText) else it.lastAnnouncementText,
            connectionStatus =
              when {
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
    val initialVehicle = state.selectedVehicle

    val fwd = activeForwardStops.ifEmpty { route.stops }
    val rev = activeReverseStops.ifEmpty { fwd.reversed().mapIndexed { i, s -> s.copy(orderIndex = i) } }
    geofenceEngine.reset(fwd, rev)
    audioEngine.updateSettings(_dspSettings.value)
    audioEngine.startStream()

    _telemetry.update {
      it.copy(
        isTracking = true,
        selectedVehicle = initialVehicle,
        connectionStatus = ConnectionStatus.CONNECTING,
        geofencePhase = GeofencePhase.APPROACHING,
        errorMessage = null,
      )
    }
    logger.info(
      "Tracking",
      "Старт мониторинга: №${route.number} (${initialVehicle?.boardNumber ?: "поиск борта Bustime..."})",
    )

    trackingJob =
      scope.launch {
        var trackedVehicle = initialVehicle
        while (isActive) {
          val curState = _telemetry.value
          val activeRoute = curState.selectedRoute ?: break
          val activeVehicle = curState.selectedVehicle ?: trackedVehicle

          val result = transitRepository.fetchVehiclesOnLine(activeRoute)
          if (result.vehicles.isNotEmpty()) {
            _availableVehicles.value = result.vehicles
            val matched =
              if (activeVehicle != null) {
                result.vehicles.firstOrNull {
                  it.id == activeVehicle.id || it.boardNumber == activeVehicle.boardNumber
                } ?: pickNearestOrFirst(result.vehicles) ?: result.vehicles.first()
              } else {
                pickNearestOrFirst(result.vehicles) ?: result.vehicles.first()
              }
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
          delay(BustimeApiConfig.POLL_INTERVAL_MS)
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
        headingDeg = vehicle.headingDeg,
        speedKmh = vehicle.speedKmh,
        arrivalRadiusMeters = cfg.arrivalRadiusMeters.toDouble(),
        departureRadiusMeters = cfg.departureRadiusMeters.toDouble(),
        alignByAzimuth = true,
      )

    if (eval != null) {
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
    transitRepository.closeLiveStreams()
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
