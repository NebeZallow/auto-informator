package com.example.data.transit

import com.example.domain.geofence.HaversineCalculator
import com.example.domain.model.BusStop
import com.example.domain.model.TransitRoute
import com.example.domain.model.VehicleUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Симулятор движения автобуса/троллейбуса по реальным координатам остановок г. Кирова.
 * Позволяет проверить срабатывание геозон (вход ≤ 40 м, стоянка, выход > 50 м)
 * и работу сабвуфера Edifier T5 прямо дома без ожидания реального рейса.
 */
@Singleton
class RouteEmulator @Inject constructor() {
  private var currentLat: Double = 58.5822
  private var currentLon: Double = 49.6377
  private var targetStopIndex: Int = 0
  private var dwellTicksRemaining: Int = 0
  private var activeRouteId: String? = null

  fun reset(route: TransitRoute) {
    val stops = route.stops
    activeRouteId = route.id
    if (stops.isEmpty()) return
    val first = stops.first()
    // Стартуем за ~130 метров до первой остановки, чтобы быстро продемонстрировать подъезд и вход в 40 м
    currentLat = first.latitude - 0.00095
    currentLon = first.longitude - 0.00075
    targetStopIndex = 0
    dwellTicksRemaining = 0
  }

  /**
   * Продвигает виртуальный борт на один шаг опроса ([stepSeconds] сек).
   * На каждой остановке делает короткую паузу (имитация посадки пассажиров),
   * затем ускоряется и выходит за радиус > 50 м.
   */
  fun step(route: TransitRoute, baseVehicle: VehicleUnit, stepSeconds: Double = 1.5): VehicleUnit {
    val stops = route.stops
    if (stops.isEmpty()) return baseVehicle
    if (activeRouteId != route.id) {
      reset(route)
    }

    val target: BusStop = stops[targetStopIndex % stops.size]

    if (dwellTicksRemaining > 0) {
      dwellTicksRemaining--
      if (dwellTicksRemaining == 0) {
        // После стоянки выдвигаемся от текущей остановки к следующей
        targetStopIndex = (targetStopIndex + 1) % stops.size
      }
      return baseVehicle.copy(
        latitude = currentLat,
        longitude = currentLon,
        speedKmh = 0.0,
        updatedAtMillis = System.currentTimeMillis(),
        isSimulated = true,
      )
    }

    val distanceToTarget =
      HaversineCalculator.distanceMeters(
        currentLat,
        currentLon,
        target.latitude,
        target.longitude,
      )

    // Скорость ~14 м/с (~50 км/ч) на перегоне, плавное снижение до 9 м/с (~32 км/ч) перед остановкой
    val stepMeters = if (distanceToTarget < 120.0) 13.5 * stepSeconds else 28.0 * stepSeconds

    val heading = bearingDegrees(currentLat, currentLon, target.latitude, target.longitude)

    if (distanceToTarget <= stepMeters || distanceToTarget <= 18.0) {
      currentLat = target.latitude
      currentLon = target.longitude
      dwellTicksRemaining = 3 // ~4.5 секунды стоянки на остановке
      return baseVehicle.copy(
        latitude = currentLat,
        longitude = currentLon,
        speedKmh = 0.0,
        headingDeg = heading,
        updatedAtMillis = System.currentTimeMillis(),
        isSimulated = true,
      )
    }

    val ratio = stepMeters / distanceToTarget
    currentLat += (target.latitude - currentLat) * ratio
    currentLon += (target.longitude - currentLon) * ratio
    val speedKmh = (stepMeters / stepSeconds) * 3.6

    return baseVehicle.copy(
      latitude = currentLat,
      longitude = currentLon,
      speedKmh = speedKmh,
      headingDeg = heading,
      updatedAtMillis = System.currentTimeMillis(),
      isSimulated = true,
    )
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
