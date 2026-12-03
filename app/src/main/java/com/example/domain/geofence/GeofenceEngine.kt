package com.example.domain.geofence

import com.example.domain.model.AnnouncementEvent
import com.example.domain.model.BusStop
import com.example.domain.model.GeofencePhase
import com.example.domain.model.RouteDirection
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

data class GeofenceEvaluation(
  val currentStop: BusStop,
  val nextStop: BusStop,
  val direction: RouteDirection,
  val distanceMeters: Double,
  val phase: GeofencePhase,
  val announcedArrivalForCurrent: Boolean,
  val announcedDepartureForCurrent: Boolean,
  val announcement: AnnouncementEvent? = null,
)

/**
 * Направленный конечный автомат геозон остановок с защитой от повторного срабатывания
 * и определением направления движения (прямой / обратный рейс) по азимуту борта:
 * - Прибытие: вход в ≤ 40 м (или ≤ 45 м при остановке/замедлении) -> «Остановка [Название]».
 * - Отправление: выход > 55 м при движении -> «Осторожно, двери закрываются. Следующая остановка — [Название]».
 * - Флаги [announcedArrival] / [announcedDeparture] предотвращают повторы на длинных светофорах.
 */
class GeofenceEngine @Inject constructor() {
  private var forwardStops: List<BusStop> = emptyList()
  private var reverseStops: List<BusStop> = emptyList()
  private var activeDirection: RouteDirection = RouteDirection.FORWARD

  private var targetIndex: Int = 0
  private var phase: GeofencePhase = GeofencePhase.IDLE
  private var announcedArrival: Boolean = false
  private var announcedDeparture: Boolean = false
  private var directionLocked: Boolean = false

  fun reset(
    forward: List<BusStop>,
    reverse: List<BusStop> = emptyList(),
    initialTargetIndex: Int = 0,
  ) {
    forwardStops = forward
    reverseStops = reverse.ifEmpty { forward.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) } }
    activeDirection = RouteDirection.FORWARD
    targetIndex = if (forwardStops.isEmpty()) 0 else initialTargetIndex.coerceIn(forwardStops.indices)
    phase = if (forwardStops.isEmpty()) GeofencePhase.IDLE else GeofencePhase.APPROACHING
    announcedArrival = false
    announcedDeparture = false
    directionLocked = false
  }

  private fun activeStops(): List<BusStop> =
    if (activeDirection == RouteDirection.FORWARD) forwardStops else reverseStops

  fun evaluate(
    vehicleLat: Double,
    vehicleLon: Double,
    headingDeg: Double = 0.0,
    speedKmh: Double = 0.0,
    arrivalRadiusMeters: Double = 40.0,
    departureRadiusMeters: Double = 55.0,
    alignByAzimuth: Boolean = true,
  ): GeofenceEvaluation? {
    if (forwardStops.isEmpty()) return null

    // Определение прямого/обратного направления и ближайшей попутной остановки при старте по азимуту
    if (alignByAzimuth && !directionLocked && speedKmh >= 4.0) {
      detectBestDirectionAndStop(vehicleLat, vehicleLon, headingDeg)
      directionLocked = true
    }

    val stops = activeStops()
    if (stops.isEmpty()) return null

    val safeIndex = targetIndex.coerceIn(stops.indices)
    val currentTarget = stops[safeIndex]
    val nextIdx = (safeIndex + 1) % stops.size
    val upcomingStop = stops[nextIdx]

    val distance =
      HaversineCalculator.distanceMeters(
        vehicleLat,
        vehicleLon,
        currentTarget.latitude,
        currentTarget.longitude,
      )

    var triggeredAnnouncement: AnnouncementEvent? = null

    val effectiveArrivalThreshold =
      if (speedKmh <= 6.0) maxOf(arrivalRadiusMeters, 43.0) else arrivalRadiusMeters

    when (phase) {
      GeofencePhase.IDLE,
      GeofencePhase.APPROACHING,
      GeofencePhase.DEPARTED -> {
        if (distance <= effectiveArrivalThreshold && !announcedArrival) {
          phase = GeofencePhase.AT_STOP
          announcedArrival = true
          announcedDeparture = false
          val nextName = upcomingStop.name.takeIf { stops.size > 1 }
          triggeredAnnouncement = AnnouncementEvent.Arrival(
            stopName = currentTarget.name,
            nextStopName = nextName,
          )
        } else {
          phase = GeofencePhase.APPROACHING
        }
      }

      GeofencePhase.AT_STOP -> {
        // Выход за пределы > 55 м при движении -> объявление отправления к следующей остановке
        if (distance > departureRadiusMeters && !announcedDeparture) {
          phase = GeofencePhase.DEPARTED
          announcedDeparture = true
          targetIndex = nextIdx
          announcedArrival = false
          announcedDeparture = false
          val newTarget = stops[targetIndex]
          triggeredAnnouncement = AnnouncementEvent.Departure(stopName = newTarget.name)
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
            direction = activeDirection,
            distanceMeters = newDistance,
            phase = phase,
            announcedArrivalForCurrent = false,
            announcedDepartureForCurrent = true,
            announcement = triggeredAnnouncement,
          )
        }
      }
    }

    return GeofenceEvaluation(
      currentStop = currentTarget,
      nextStop = upcomingStop,
      direction = activeDirection,
      distanceMeters = distance,
      phase = phase,
      announcedArrivalForCurrent = announcedArrival,
      announcedDepartureForCurrent = announcedDeparture,
      announcement = triggeredAnnouncement,
    )
  }

  private fun detectBestDirectionAndStop(lat: Double, lon: Double, headingDeg: Double) {
    val fwdCandidate = bestAlignedStop(forwardStops, lat, lon, headingDeg)
    val revCandidate = bestAlignedStop(reverseStops, lat, lon, headingDeg)

    if (revCandidate != null && (fwdCandidate == null || revCandidate.score > fwdCandidate.score)) {
      activeDirection = RouteDirection.REVERSE
      targetIndex = revCandidate.stopIndex
    } else if (fwdCandidate != null) {
      activeDirection = RouteDirection.FORWARD
      targetIndex = fwdCandidate.stopIndex
    }
  }

  private data class AlignmentCandidate(val stopIndex: Int, val score: Double)

  private fun bestAlignedStop(
    stops: List<BusStop>,
    lat: Double,
    lon: Double,
    headingDeg: Double,
  ): AlignmentCandidate? {
    if (stops.size < 2) return null
    var best: AlignmentCandidate? = null
    for (i in stops.indices) {
      val s = stops[i]
      val dist = HaversineCalculator.distanceMeters(lat, lon, s.latitude, s.longitude)
      val segBearing =
        if (i > 0) {
          val prev = stops[i - 1]
          bearingDegrees(prev.latitude, prev.longitude, s.latitude, s.longitude)
        } else {
          val next = stops[1]
          bearingDegrees(s.latitude, s.longitude, next.latitude, next.longitude)
        }
      val routeAngleDiff = abs(((headingDeg - segBearing + 540.0) % 360.0) - 180.0)
      val routeDirWeight = cos(Math.toRadians(routeAngleDiff))

      val bearingToStop = bearingDegrees(lat, lon, s.latitude, s.longitude)
      val aheadAngleDiff = abs(((headingDeg - bearingToStop + 540.0) % 360.0) - 180.0)
      val aheadWeight = if (dist < 45.0) 1.0 else cos(Math.toRadians(aheadAngleDiff))

      val score = routeDirWeight * 1000.0 + aheadWeight * 250.0 - dist * 0.15
      if (best == null || score > best.score) {
        best = AlignmentCandidate(i, score)
      }
    }
    return best
  }

  private fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val phi1 = Math.toRadians(lat1)
    val phi2 = Math.toRadians(lat2)
    val dLon = Math.toRadians(lon2 - lon1)
    val y = sin(dLon) * cos(phi2)
    val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
    return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
  }
}
