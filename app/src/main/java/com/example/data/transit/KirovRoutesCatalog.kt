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
    "Т5" to "ул. Московская — Площадь XX партсъезда",
    "Т7" to "ул. Московская — Центральный рынок",
    "Т8" to "ул. Московская — пр. Строителей (кольцевой)",
  )

  /**
   * Встроенный справочник-фолбэк внутренних ID маршрутов ЦДС Кирова (`marsh_list`):
   * - Автобусы: `1000 + номер` (№1 -> 1001, №12 -> 1012, №21 -> 1021, №23 -> 1023, №90 -> 1090 и т.д.)
   * - Троллейбусы: `2000 + номер` (Т1 -> 2001, Т3 -> 2003, Т4 -> 2004, Т5 -> 2005, Т7 -> 2007, Т8 -> 2008)
   */
  private val explicitCdsInternalIds: Map<String, String> = mapOf(
    "BUS_1" to "1001",
    "BUS_2" to "1002",
    "BUS_3" to "1003",
    "BUS_5" to "1005",
    "BUS_8" to "1008",
    "BUS_9" to "1009",
    "BUS_10" to "1010",
    "BUS_11" to "1011",
    "BUS_12" to "1012",
    "BUS_14" to "1014",
    "BUS_15" to "1015",
    "BUS_16" to "1016",
    "BUS_19" to "1019",
    "BUS_20" to "1020",
    "BUS_21" to "1021",
    "BUS_22" to "1022",
    "BUS_23" to "1023",
    "BUS_26" to "1026",
    "BUS_33" to "1033",
    "BUS_38" to "1038",
    "BUS_39" to "1039",
    "BUS_44" to "1044",
    "BUS_46" to "1046",
    "BUS_К46" to "1046",
    "BUS_47" to "1047",
    "BUS_50" to "1050",
    "BUS_51" to "1051",
    "BUS_52" to "1052",
    "BUS_53" to "1053",
    "BUS_К53" to "1053",
    "BUS_54" to "1054",
    "BUS_55" to "1055",
    "BUS_61" to "1061",
    "BUS_67" to "1067",
    "BUS_70" to "1070",
    "BUS_74" to "1074",
    "BUS_84" to "1084",
    "BUS_87" to "1087",
    "BUS_90" to "1090",
    "BUS_101" to "1101",
    "BUS_103" to "1103",
    "BUS_116" to "1116",
    "BUS_129" to "1129",
    "BUS_702" to "1702",
    "TROLLEY_Т1" to "2001",
    "TROLLEY_Т3" to "2003",
    "TROLLEY_Т4" to "2004",
    "TROLLEY_Т5" to "2005",
    "TROLLEY_Т7" to "2007",
    "TROLLEY_Т8" to "2008",
  )

  fun resolveFallbackCdsId(routeNumber: String, type: TransportType): String {
    val cleanNum = routeNumber.trim().uppercase()
      .replace('T', 'Т')
      .replace('K', 'К')
    val key = "${type.apiCode}_$cleanNum"
    explicitCdsInternalIds[key]?.let { return it }

    val digits = cleanNum.filter { it.isDigit() }.toIntOrNull()
    return when {
      type == TransportType.TROLLEYBUS && digits != null -> (2000 + digits).toString()
      type == TransportType.BUS && digits != null && digits < 1000 -> (1000 + digits).toString()
      type == TransportType.BUS && digits != null -> digits.toString()
      else -> "1001"
    }
  }

  val routes: List<TransitRoute> =
    kirovBusDefinitions.map { (num, title) ->
      TransitRoute(
        id = "bus_${num.lowercase()}",
        number = num,
        title = title,
        transportType = TransportType.BUS,
        stops = centralKirovStops,
        cdsInternalId = resolveFallbackCdsId(num, TransportType.BUS),
      )
    } + kirovTrolleyDefinitions.map { (num, title) ->
      TransitRoute(
        id = "trolley_${num.lowercase()}",
        number = num,
        title = title,
        transportType = TransportType.TROLLEYBUS,
        stops = centralKirovStops,
        cdsInternalId = resolveFallbackCdsId(num, TransportType.TROLLEYBUS),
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
