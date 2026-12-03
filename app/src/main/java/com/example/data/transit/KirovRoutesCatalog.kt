package com.example.data.transit

import com.example.domain.model.BusStop
import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Справочник маршрутов и реальных координат остановок г. Кирова
 * для работы автоинформатора, геозонирования и встроенного режима эмуляции.
 */
@Singleton
class KirovRoutesCatalog @Inject constructor() {

  private val centralKirovStops = listOf(
    BusStop(
      id = "stop_zd_vokzal",
      name = "ЖД вокзал",
      latitude = 58.583344,
      longitude = 49.638512,
      orderIndex = 0,
    ),
    BusStop(
      id = "stop_tsum",
      name = "ЦУМ",
      latitude = 58.597352,
      longitude = 49.663189,
      orderIndex = 1,
    ),
    BusStop(
      id = "stop_filarmonia",
      name = "Филармония",
      latitude = 58.599723,
      longitude = 49.679114,
      orderIndex = 2,
    ),
    BusStop(
      id = "stop_teatralnaya",
      name = "Театральная площадь",
      latitude = 58.603511,
      longitude = 49.667151,
      orderIndex = 3,
    ),
    BusStop(
      id = "stop_oktyabrsky",
      name = "Октябрьский проспект",
      latitude = 58.618455,
      longitude = 49.658210,
      orderIndex = 4,
    ),
  )

  private val route1Stops = listOf(
    centralKirovStops[0].copy(orderIndex = 0),
    centralKirovStops[1].copy(orderIndex = 1),
    centralKirovStops[3].copy(orderIndex = 2),
    centralKirovStops[4].copy(orderIndex = 3),
  )

  private val trolley8Stops = listOf(
    centralKirovStops[4].copy(orderIndex = 0),
    centralKirovStops[3].copy(orderIndex = 1),
    centralKirovStops[2].copy(orderIndex = 2),
    centralKirovStops[1].copy(orderIndex = 3),
    centralKirovStops[0].copy(orderIndex = 4),
  )

  val routes: List<TransitRoute> = listOf(
    TransitRoute(
      id = "bus_21",
      number = "21",
      title = "ЖД вокзал — Театральная пл. — Октябрьский пр.",
      transportType = TransportType.BUS,
      stops = centralKirovStops,
    ),
    TransitRoute(
      id = "bus_1",
      number = "1",
      title = "ЖД вокзал — ЦУМ — Октябрьский проспект",
      transportType = TransportType.BUS,
      stops = route1Stops,
    ),
    TransitRoute(
      id = "bus_23",
      number = "23",
      title = "Центральный узел • Филармония — Театральная пл.",
      transportType = TransportType.BUS,
      stops = centralKirovStops.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) },
    ),
    TransitRoute(
      id = "trolley_1",
      number = "1",
      title = "Троллейбус №1 • ЖД вокзал — Театральная пл.",
      transportType = TransportType.TROLLEYBUS,
      stops = centralKirovStops,
    ),
    TransitRoute(
      id = "trolley_8",
      number = "8",
      title = "Троллейбус №8 • Октябрьский пр. — ЖД вокзал",
      transportType = TransportType.TROLLEYBUS,
      stops = trolley8Stops,
    ),
  )

  fun getRoutesByType(type: TransportType): List<TransitRoute> =
    routes.filter { it.transportType == type }

  fun getDefaultSimulatedVehicles(route: TransitRoute): List<VehicleUnit> {
    val firstStop = route.stops.firstOrNull() ?: return emptyList()
    return when (route.transportType) {
      TransportType.BUS -> listOf(
        VehicleUnit(
          id = "${route.id}_sim_1",
          boardNumber = "А 405 КВ 43 (Эмулятор)",
          routeId = route.id,
          routeNumber = route.number,
          transportType = TransportType.BUS,
          latitude = firstStop.latitude - 0.0011,
          longitude = firstStop.longitude - 0.0008,
          speedKmh = 34.0,
          headingDeg = 42.0,
          updatedAtMillis = System.currentTimeMillis(),
          isSimulated = true,
        ),
        VehicleUnit(
          id = "${route.id}_sim_2",
          boardNumber = "В 712 МН 43 (Эмулятор)",
          routeId = route.id,
          routeNumber = route.number,
          transportType = TransportType.BUS,
          latitude = firstStop.latitude,
          longitude = firstStop.longitude,
          speedKmh = 0.0,
          headingDeg = 35.0,
          updatedAtMillis = System.currentTimeMillis(),
          isSimulated = true,
        ),
      )

      TransportType.TROLLEYBUS -> listOf(
        VehicleUnit(
          id = "${route.id}_sim_1",
          boardNumber = "Троллейбус №318 (Эмулятор)",
          routeId = route.id,
          routeNumber = route.number,
          transportType = TransportType.TROLLEYBUS,
          latitude = firstStop.latitude - 0.0009,
          longitude = firstStop.longitude - 0.0006,
          speedKmh = 29.0,
          headingDeg = 48.0,
          updatedAtMillis = System.currentTimeMillis(),
          isSimulated = true,
        ),
        VehicleUnit(
          id = "${route.id}_sim_2",
          boardNumber = "Троллейбус №402 (Эмулятор)",
          routeId = route.id,
          routeNumber = route.number,
          transportType = TransportType.TROLLEYBUS,
          latitude = firstStop.latitude,
          longitude = firstStop.longitude,
          speedKmh = 0.0,
          headingDeg = 40.0,
          updatedAtMillis = System.currentTimeMillis(),
          isSimulated = true,
        ),
      )
    }
  }
}
