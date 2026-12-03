package com.example.data.transit

import com.example.domain.model.BusStop
import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Полный справочник действующих маршрутов общественного транспорта г. Кирова
 * (автобусы 1–702, ночные/спецрейсы К46, К53 и троллейбусы Т1–Т8),
 * а также базовые координаты остановок для офлайн-резерва и режима эмуляции.
 */
@Singleton
class KirovRoutesCatalog @Inject constructor() {

  private val centralKirovStops = listOf(
    BusStop("stop_zd_vokzal", "ЖД вокзал", 58.583344, 49.638512, 0),
    BusStop("stop_tsum", "ЦУМ", 58.597352, 49.663189, 1),
    BusStop("stop_filarmonia", "Филармония", 58.599723, 49.679114, 2),
    BusStop("stop_teatralnaya", "Театральная площадь", 58.603511, 49.667151, 3),
    BusStop("stop_oktyabrsky", "Октябрьский проспект", 58.618455, 49.658210, 4),
  )

  private val kirovBusDefinitions: List<Pair<String, String>> = listOf(
    "1" to "ТЭЦ-4 — Автовокзал — ЖД вокзал — Ипподром",
    "2" to "Порошино — Театральная пл. — Центр",
    "3" to "ЖД вокзал — ул. Ленина — Нововятский район",
    "5" to "ул. Андрея Упита — Октябрьский пр. — ЮЗР",
    "8" to "Кольцевой маршрут (Центр — ЮЗР)",
    "9" to "ул. Производственная — Центр — ул. Профсоюзная",
    "10" to "ул. Мебельщиков — Театральная пл. — ОДНТ",
    "11" to "ул. Ленина — Солнечный берег",
    "12" to "Филейка — Центр — ул. Воровского",
    "14" to "ул. Лепсе — Театральная пл. — Чистые Пруды",
    "15" to "ул. Производственная — Филейка",
    "16" to "Авитек — Центр — Коминтерн",
    "19" to "ТЭЦ-5 — Филейка",
    "20" to "ул. Свердлова — ЮЗР",
    "21" to "ЖД вокзал — Театральная пл. — ОДНТ",
    "22" to "Коминтерн — Филейка — Центр",
    "23" to "ул. Ленина — Театральная пл. — Филармония",
    "26" to "ул. Производственная — ул. Ленина",
    "33" to "ул. Дзержинского — Солнечный берег",
    "38" to "Чистые Пруды — Центр — Филейка",
    "39" to "Кольцевой (Центр — Филейка — ЮЗР)",
    "44" to "Сошени — Нововятск — ЖД вокзал",
    "46" to "Пл. XX партсъезда — Нововятск",
    "К46" to "Пл. XX партсъезда — Механический завод (вечерний)",
    "47" to "ул. Лепсе — Радужный",
    "50" to "ул. Московская — Филейка",
    "51" to "ЖД вокзал — пл. XX партсъезда",
    "52" to "Радужный — Нововятск — Центр",
    "53" to "Завод Сельмаш — ЖД вокзал — пл. XX партсъезда",
    "К53" to "Пл. XX партсъезда — ЖД вокзал / Дороничи",
    "54" to "ул. Воровского — ул. Ленина — Радужный",
    "55" to "Метроград — Центр — Солнечный берег",
    "61" to "Зональный институт — ЮЗР",
    "67" to "ул. Упита — ЦУМ — Зональный институт",
    "70" to "ул. Строителей — Центр — Филейка",
    "74" to "ул. Советская — ул. Производственная",
    "84" to "мкр. Озерки — Центр — Филейка",
    "87" to "Нововятск — ул. Ленина — ЮЗР",
    "90" to "ул. Слободская — Центр — ул. Производственная",
    "101" to "Киров — Лянгасово (пригородный)",
    "103" to "Киров — Слободской",
    "116" to "Киров — Дороничи / Победилово",
    "129" to "Киров — Костино",
    "702" to "Пригородное направление 702 (ЦДС Киров)",
  )

  private val kirovTrolleyDefinitions: List<Pair<String, String>> = listOf(
    "Т1" to "Завод «Сельмаш» — Площадь XX партсъезда",
    "Т3" to "ул. Чапаева — Площадь XX партсъезда",
    "Т4" to "ул. Чапаева — Площадь Лепсе — XX партсъезда",
    "Т7" to "ул. Московская — Центральный рынок",
    "Т8" to "ул. Московская — пр. Строителей (кольцевой)",
  )

  val routes: List<TransitRoute> =
    kirovBusDefinitions.map { (num, title) ->
      TransitRoute(
        id = "bus_${num.lowercase()}",
        number = num,
        title = title,
        transportType = TransportType.BUS,
        stops = centralKirovStops,
      )
    } + kirovTrolleyDefinitions.map { (num, title) ->
      TransitRoute(
        id = "trolley_${num.lowercase()}",
        number = num,
        title = title,
        transportType = TransportType.TROLLEYBUS,
        stops = centralKirovStops,
      )
    }

  fun getRoutesByType(type: TransportType): List<TransitRoute> =
    routes.filter { it.transportType == type }

  fun getDefaultSimulatedVehicles(route: TransitRoute): List<VehicleUnit> {
    val firstStop = route.stops.firstOrNull() ?: return emptyList()
    return when (route.transportType) {
      TransportType.BUS -> listOf(
        VehicleUnit(
          id = "${route.id}_sim_1",
          boardNumber = "А 405 КВ 43 (Эмулятор)",
          garageNumber = "142",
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
          garageNumber = "208",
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
          garageNumber = "318",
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
          garageNumber = "402",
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
