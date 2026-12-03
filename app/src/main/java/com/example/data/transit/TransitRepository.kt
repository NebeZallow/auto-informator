package com.example.data.transit

import com.example.data.logging.AppLogger
import com.example.data.remote.CdsApiConfig
import com.example.data.remote.CdsResponseParser
import com.example.data.remote.CdsVyatkaService
import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import javax.inject.Inject
import javax.inject.Singleton

data class VehicleFetchResult(
  val vehicles: List<VehicleUnit>,
  val isLiveCds: Boolean,
  val errorMessage: String? = null,
)

interface TransitRepository {
  fun getRoutes(type: TransportType): List<TransitRoute>
  fun getSimulatedVehicles(route: TransitRoute): List<VehicleUnit>
  suspend fun fetchVehiclesOnLine(route: TransitRoute, emulationMode: Boolean): VehicleFetchResult
  fun resetEmulation(route: TransitRoute)
  fun stepEmulation(route: TransitRoute, vehicle: VehicleUnit): VehicleUnit
}

@Singleton
class TransitRepositoryImpl @Inject constructor(
  private val cdsService: CdsVyatkaService,
  private val parser: CdsResponseParser,
  private val catalog: KirovRoutesCatalog,
  private val emulator: RouteEmulator,
  private val logger: AppLogger,
) : TransitRepository {

  override fun getRoutes(type: TransportType): List<TransitRoute> =
    catalog.getRoutesByType(type)

  override fun getSimulatedVehicles(route: TransitRoute): List<VehicleUnit> =
    catalog.getDefaultSimulatedVehicles(route)

  override suspend fun fetchVehiclesOnLine(
    route: TransitRoute,
    emulationMode: Boolean,
  ): VehicleFetchResult {
    if (emulationMode) {
      val simList = catalog.getDefaultSimulatedVehicles(route)
      return VehicleFetchResult(vehicles = simList, isLiveCds = false)
    }

    return try {
      val response =
        cdsService.fetchVehicles(
          url = CdsApiConfig.ENDPOINT_VEHICLES_JSON,
          routeNumber = route.number,
          transportTypeCode = route.transportType.apiCode,
        )
      if (response.isSuccessful) {
        val bodyText = response.body()?.string().orEmpty()
        val parsed =
          parser.parseVehicles(
            rawPayload = bodyText,
            routeId = route.id,
            routeNumber = route.number,
            transportType = route.transportType,
          )
        if (parsed.isNotEmpty()) {
          logger.net(
            "CDS",
            "Получено ${parsed.size} борт(ов) для маршрута ${route.number} (${route.transportType.labelRu})",
          )
          VehicleFetchResult(vehicles = parsed, isLiveCds = true)
        } else {
          val msg = "ЦДС вернул пустой или нестандартный ответ (HTTP ${response.code()})"
          logger.warn("CDS", msg)
          VehicleFetchResult(
            vehicles = emptyList(),
            isLiveCds = false,
            errorMessage = msg,
          )
        }
      } else {
        val msg = "Ошибка ЦДС Вятка: HTTP ${response.code()}"
        logger.warn("CDS", msg)
        VehicleFetchResult(
          vehicles = emptyList(),
          isLiveCds = false,
          errorMessage = msg,
        )
      }
    } catch (e: Exception) {
      val msg = "Сетевая ошибка ЦДС: ${e.message ?: e.javaClass.simpleName}"
      logger.error("CDS", msg, e)
      VehicleFetchResult(
        vehicles = emptyList(),
        isLiveCds = false,
        errorMessage = msg,
      )
    }
  }

  override fun resetEmulation(route: TransitRoute) {
    emulator.reset(route)
    logger.geo("Emulator", "Сброс эмуляции на маршрут №${route.number} (${route.title})")
  }

  override fun stepEmulation(route: TransitRoute, vehicle: VehicleUnit): VehicleUnit =
    emulator.step(route, vehicle)
}
