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
)

data class VehicleUnit(
  val id: String,
  val boardNumber: String,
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
  DEPARTED("Отправление (> 50 м)"),
}

sealed interface AnnouncementEvent {
  val stopName: String
  val spokenText: String

  data class Arrival(override val stopName: String) : AnnouncementEvent {
    override val spokenText: String = "Остановка $stopName"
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
  EMULATION("Эмуляция • Активна"),
  ERROR_FALLBACK("Ошибка сети • Повтор"),
}

data class TrackingTelemetry(
  val isTracking: Boolean = false,
  val isEmulationMode: Boolean = true,
  val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
  val selectedType: TransportType = TransportType.BUS,
  val selectedRoute: TransitRoute? = null,
  val selectedVehicle: VehicleUnit? = null,
  val currentStop: BusStop? = null,
  val nextStop: BusStop? = null,
  val distanceToTargetMeters: Double = 0.0,
  val speedKmh: Double = 0.0,
  val geofencePhase: GeofencePhase = GeofencePhase.IDLE,
  val lastAnnouncementText: String = "Нет объявлений",
  val lastUpdatedMillis: Long = 0L,
  val errorMessage: String? = null,
)
