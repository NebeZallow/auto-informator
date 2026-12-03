package com.example.domain.model

enum class TransportType(val labelRu: String, val apiCode: String) {
  BUS("Автобус", "bus"),
  TROLLEYBUS("Троллейбус", "trolley"),
}

data class BusStop(
  val id: String,
  val name: String,
  val latitude: Double,
  val longitude: Double,
  val orderIndex: Int,
)

data class TransitRoute(
  val id: String,
  val number: String,
  val title: String,
  val transportType: TransportType,
  val stops: List<BusStop>,
  val cdsInternalId: String? = null,
)

enum class RouteDirection(val labelRu: String) {
  FORWARD("Прямой рейс"),
  REVERSE("Обратный рейс"),
}

data class VehicleUnit(
  val id: String,
  val boardNumber: String,
  val garageNumber: String? = null,
  val routeId: String,
  val routeNumber: String,
  val transportType: TransportType,
  val latitude: Double,
  val longitude: Double,
  val speedKmh: Double,
  val headingDeg: Double,
  val updatedAtMillis: Long,
  val isSimulated: Boolean = false,
)

enum class GeofencePhase(val labelRu: String) {
  IDLE("Ожидание"),
  APPROACHING("Подъезд к остановке"),
  AT_STOP("На остановке (≤ 40 м)"),
  DEPARTED("Отправление (> 55 м)"),
}

sealed interface AnnouncementEvent {
  val stopName: String
  val spokenText: String

  data class Arrival(
    override val stopName: String,
    val nextStopName: String? = null,
  ) : AnnouncementEvent {
    override val spokenText: String =
      if (nextStopName != null) {
        "Остановка $stopName. Следующая остановка — $nextStopName"
      } else {
        "Остановка $stopName"
      }
  }

  data class Departure(override val stopName: String) : AnnouncementEvent {
    override val spokenText: String =
      "Осторожно, двери закрываются. Следующая остановка — $stopName"
  }
}

enum class ConnectionStatus(val labelRu: String) {
  DISCONNECTED("Отключено"),
  CONNECTING("Подключение к ЦДС..."),
  ONLINE_CDS("ЦДС Вятка • Онлайн"),
  EMPTY_LINE("ЦДС Вятка • Нет бортов на линии"),
  EMULATION("Эмуляция • Активна"),
  ERROR_FALLBACK("Ошибка сети • Повтор"),
}

data class TrackingTelemetry(
  val isTracking: Boolean = false,
  val isEmulationMode: Boolean = false,
  val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
  val selectedType: TransportType = TransportType.BUS,
  val selectedRoute: TransitRoute? = null,
  val selectedVehicle: VehicleUnit? = null,
  val activeDirection: RouteDirection = RouteDirection.FORWARD,
  val stopSchemeSource: String = "Локальный справочник",
  val currentStop: BusStop? = null,
  val nextStop: BusStop? = null,
  val distanceToTargetMeters: Double = 0.0,
  val speedKmh: Double = 0.0,
  val headingDeg: Double = 0.0,
  val geofencePhase: GeofencePhase = GeofencePhase.IDLE,
  val lastAnnouncementText: String = "Нет объявлений",
  val lastUpdatedMillis: Long = 0L,
  val errorMessage: String? = null,
)
