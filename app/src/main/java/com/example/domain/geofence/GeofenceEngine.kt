package com.example.domain.geofence

import com.example.domain.model.AnnouncementEvent
import com.example.domain.model.BusStop
import com.example.domain.model.GeofencePhase
import javax.inject.Inject

data class GeofenceEvaluation(
  val currentStop: BusStop,
  val nextStop: BusStop,
  val distanceMeters: Double,
  val phase: GeofencePhase,
  val announcement: AnnouncementEvent? = null,
)

/**
 * Конечный автомат геозон остановок:
 * - Вход в радиус [arrivalRadiusMeters] (35–40 м) -> объявление прибытия («Остановка [Название]»).
 * - Выход за пределы [departureRadiusMeters] (> 50 м) -> объявление отправления («Осторожно, двери закрываются...»).
 */
class GeofenceEngine @Inject constructor() {
  private var stops: List<BusStop> = emptyList()
  private var targetIndex: Int = 0
  private var phase: GeofencePhase = GeofencePhase.IDLE

  fun reset(routeStops: List<BusStop>, initialTargetIndex: Int = 0) {
    stops = routeStops
    targetIndex = if (routeStops.isEmpty()) 0 else initialTargetIndex.coerceIn(routeStops.indices)
    phase = if (routeStops.isEmpty()) GeofencePhase.IDLE else GeofencePhase.APPROACHING
  }

  fun evaluate(
    vehicleLat: Double,
    vehicleLon: Double,
    arrivalRadiusMeters: Double = 38.0,
    departureRadiusMeters: Double = 50.0,
  ): GeofenceEvaluation? {
    if (stops.isEmpty()) return null

    val currentTarget = stops[targetIndex]
    val nextIdx = (targetIndex + 1) % stops.size
    val upcomingStop = stops[nextIdx]
    val distance =
      HaversineCalculator.distanceMeters(
        vehicleLat,
        vehicleLon,
        currentTarget.latitude,
        currentTarget.longitude,
      )

    var triggeredAnnouncement: AnnouncementEvent? = null

    when (phase) {
      GeofencePhase.IDLE,
      GeofencePhase.APPROACHING,
      GeofencePhase.DEPARTED -> {
        if (distance <= arrivalRadiusMeters) {
          phase = GeofencePhase.AT_STOP
          triggeredAnnouncement = AnnouncementEvent.Arrival(currentTarget.name)
        } else {
          phase = GeofencePhase.APPROACHING
        }
      }

      GeofencePhase.AT_STOP -> {
        if (distance > departureRadiusMeters) {
          phase = GeofencePhase.DEPARTED
          targetIndex = nextIdx
          val newTarget = stops[targetIndex]
          triggeredAnnouncement = AnnouncementEvent.Departure(newTarget.name)
          val afterNewTarget = stops[(targetIndex + 1) % stops.size]
          val newDistance =
            HaversineCalculator.distanceMeters(
              vehicleLat,
              vehicleLon,
              newTarget.latitude,
              newTarget.longitude,
            )
          return GeofenceEvaluation(
            currentStop = currentTarget,
            nextStop = newTarget,
            distanceMeters = newDistance,
            phase = phase,
            announcement = triggeredAnnouncement,
          )
        }
      }
    }

    return GeofenceEvaluation(
      currentStop = currentTarget,
      nextStop = upcomingStop,
      distanceMeters = distance,
      phase = phase,
      announcement = triggeredAnnouncement,
    )
  }
}
