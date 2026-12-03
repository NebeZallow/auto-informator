package com.example.data.transit

import com.example.data.local.db.CachedRouteStopsDao
import com.example.data.local.db.CachedRouteStopsEntity
import com.example.data.logging.AppLogger
import com.example.data.remote.CdsApiConfig
import com.example.data.remote.CdsResponseParser
import com.example.data.remote.CdsStopRef
import com.example.data.remote.CdsVyatkaService
import com.example.data.remote.InMemoryCookieJar
import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassRouteParser
import com.example.domain.model.BusStop
import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import com.squareup.moshi.Moshi
import javax.inject.Inject
import javax.inject.Singleton

data class VehicleFetchResult(
  val vehicles: List<VehicleUnit>,
  val isLiveCds: Boolean,
  val isEmptyLine: Boolean = false,
  val statusMessage: String? = null,
)

data class RouteStopsSchemeResult(
  val forwardStops: List<BusStop>,
  val reverseStops: List<BusStop>,
  val sourceLabel: String,
)

interface TransitRepository {
  fun getRoutes(type: TransportType): List<TransitRoute>
  suspend fun loadActiveRoutes(type: TransportType, emulationMode: Boolean): List<TransitRoute>
  suspend fun loadRouteStopScheme(route: TransitRoute, forceRefresh: Boolean = false): RouteStopsSchemeResult
  fun getSimulatedVehicles(route: TransitRoute): List<VehicleUnit>
  suspend fun fetchVehiclesOnLine(route: TransitRoute, emulationMode: Boolean): VehicleFetchResult
  fun resetEmulation(route: TransitRoute)
  fun stepEmulation(route: TransitRoute, vehicle: VehicleUnit): VehicleUnit
}

@Singleton
class TransitRepositoryImpl @Inject constructor(
  private val cdsService: CdsVyatkaService,
  private val cookieJar: InMemoryCookieJar,
  private val parser: CdsResponseParser,
  private val overpassClient: OverpassClient,
  private val overpassParser: OverpassRouteParser,
  private val cachedStopsDao: CachedRouteStopsDao,
  private val moshi: Moshi,
  private val catalog: KirovRoutesCatalog,
  private val emulator: RouteEmulator,
  private val logger: AppLogger,
) : TransitRepository {

  companion object {
    private const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
  }

  private val portalCachedRoutes = mutableListOf<TransitRoute>()

  override fun getRoutes(type: TransportType): List<TransitRoute> =
    catalog.getRoutesByType(type)

  private suspend fun ensurePortalSessionAndRoutes(): List<TransitRoute> {
    if (portalCachedRoutes.isNotEmpty() && cookieJar.hasSessionCookies()) {
      return portalCachedRoutes
    }
    val url = CdsApiConfig.URL_MAIN_PORTAL
    return try {
      val t0 = System.currentTimeMillis()
      val resp = cdsService.fetchMainPortal(url)
      val dt = System.currentTimeMillis() - t0
      val body = resp.body()?.string().orEmpty()
      if (resp.isSuccessful) {
        val parsed = parser.parseRoutesFromPortalHtml(body)
        if (parsed.isNotEmpty()) {
          portalCachedRoutes.clear()
          portalCachedRoutes.addAll(parsed)
          logger.net(
            "CDS/Portal",
            "$url HTTP ${resp.code()} (${dt}мс) -> ${parsed.size} марш., cookies=${cookieJar.hasSessionCookies()}",
          )
        } else {
          logger.warn(
            "CDS/Portal",
            "$url HTTP ${resp.code()} -> 0 марш. Ответ[0..150]: ${body.preview150()}",
          )
        }
        parsed
      } else {
        val errText = resp.errorBody()?.string().orEmpty().ifBlank { body }
        logger.warn("CDS/Portal", "$url HTTP ${resp.code()} Ответ[0..150]: ${errText.preview150()}")
        emptyList()
      }
    } catch (e: Exception) {
      logger.error("CDS/Portal", "$url сбой соединения: ${e.message}", e)
      emptyList()
    }
  }

  override suspend fun loadActiveRoutes(
    type: TransportType,
    emulationMode: Boolean,
  ): List<TransitRoute> {
    val base = catalog.getRoutesByType(type)
    if (emulationMode) return base

    val discovered = ensurePortalSessionAndRoutes().filter { it.transportType == type }
    if (discovered.isEmpty()) return base

    val byNumber = LinkedHashMap<String, TransitRoute>()
    discovered.forEach { r -> byNumber[r.number.uppercase()] = r }
    base.forEach { r ->
      val key = r.number.uppercase()
      if (!byNumber.containsKey(key)) {
        byNumber[key] = r
      } else {
        val existing = byNumber[key]!!
        if (existing.stops.isEmpty()) {
          byNumber[key] = existing.copy(stops = r.stops)
        }
      }
    }
    return byNumber.values.toList()
  }

  override suspend fun loadRouteStopScheme(
    route: TransitRoute,
    forceRefresh: Boolean,
  ): RouteStopsSchemeResult {
    // 1. Локальный кэш Room
    if (!forceRefresh) {
      val cached = runCatching { cachedStopsDao.getRouteStops(route.id) }.getOrNull()
      if (cached != null && (System.currentTimeMillis() - cached.cachedAtMillis) < CACHE_TTL_MS) {
        val fwd = CachedRouteStopsEntity.decodeStops(moshi, cached.forwardStopsJson)
        val rev = CachedRouteStopsEntity.decodeStops(moshi, cached.reverseStopsJson)
        if (fwd.size >= 2) {
          logger.geo(
            "StopsCache",
            "№${route.number}: загружено ${fwd.size}/${rev.size} ост. из кэша (${cached.sourceLabel})",
          )
          return RouteStopsSchemeResult(
            forwardStops = fwd,
            reverseStops = rev.ifEmpty { fwd.reversed().mapIndexed { i, s -> s.copy(orderIndex = i) } },
            sourceLabel = "${cached.sourceLabel} (кэш)",
          )
        }
      }
    }

    // 2. Список остановок маршрута с m.cdsvyatka.com/marsh_stops.php?marshlist=<ID>
    ensurePortalSessionAndRoutes()
    val marshId = resolveMarshListId(route)
    val cdsStops = fetchMarshStopsFromCds(marshId, route)

    // 3. Координаты остановок г. Кирова из исправленного Overpass API (POST FormBody + Accept: */*)
    val overpassScheme = fetchStopsFromOverpass(route)

    // Если есть остановки из marsh_stops.php и карта координат из Overpass — связываем их по имени
    if (cdsStops.isNotEmpty() && overpassScheme != null) {
      val matchedStops =
        cdsStops.mapNotNull { stopRef ->
          val coords =
            overpassParser.matchCoordinateByName(stopRef.name, overpassScheme.stopCoordinatesByName)
              ?: return@mapNotNull null
          BusStop(
            id = "cds_${stopRef.code}",
            name = stopRef.name,
            latitude = coords.first,
            longitude = coords.second,
            orderIndex = 0,
          )
        }.mapIndexed { index, stop -> stop.copy(orderIndex = index) }

      if (matchedStops.size >= 2) {
        val rev = matchedStops.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) }
        val src = "ЦДС marsh_stops + OSM"
        saveStopsToCache(route, matchedStops, rev, src)
        logger.geo("Stops", "№${route.number}: сопоставлено ${matchedStops.size} ост. из marsh_stops.php + Overpass")
        return RouteStopsSchemeResult(matchedStops, rev, src)
      }
    }

    if (overpassScheme != null && overpassScheme.forwardStops.size >= 2) {
      saveStopsToCache(route, overpassScheme.forwardStops, overpassScheme.reverseStops, "OSM Overpass")
      return RouteStopsSchemeResult(
        forwardStops = overpassScheme.forwardStops,
        reverseStops = overpassScheme.reverseStops,
        sourceLabel = "OSM Overpass",
      )
    }

    val fallbackFwd = route.stops
    val fallbackRev = fallbackFwd.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) }
    logger.warn("Stops", "№${route.number}: используется локальный справочник (${fallbackFwd.size} ост.)")
    return RouteStopsSchemeResult(fallbackFwd, fallbackRev, "Локальный справочник")
  }

  private suspend fun fetchMarshStopsFromCds(marshId: String, route: TransitRoute): List<CdsStopRef> {
    val fullUrl = "${CdsApiConfig.URL_MARSH_STOPS}?marshlist=$marshId"
    return try {
      val t0 = System.currentTimeMillis()
      val resp = cdsService.fetchMarshStops(marshListId = marshId)
      val dt = System.currentTimeMillis() - t0
      val body = resp.body()?.string().orEmpty()
      if (resp.isSuccessful) {
        val stops = parser.parseMarshStopsHtml(body)
        if (stops.isNotEmpty()) {
          logger.net("CDS/Stops", "$fullUrl HTTP ${resp.code()} (${dt}мс) -> ${stops.size} ост.")
        } else {
          logger.warn(
            "CDS/Stops",
            "$fullUrl HTTP ${resp.code()} -> 0 ост. Ответ[0..150]: ${body.preview150()}",
          )
        }
        stops
      } else {
        val err = resp.errorBody()?.string().orEmpty().ifBlank { body }
        logger.warn("CDS/Stops", "$fullUrl HTTP ${resp.code()} Ответ[0..150]: ${err.preview150()}")
        emptyList()
      }
    } catch (e: Exception) {
      logger.warn("CDS/Stops", "$fullUrl ошибка: ${e.message}")
      emptyList()
    }
  }

  private suspend fun fetchStopsFromOverpass(route: TransitRoute): com.example.data.remote.OverpassRouteScheme? {
    val ql = overpassParser.buildRouteQuery(route.number, route.transportType)
    val res = overpassClient.executeQuery(ql)
    if (res.httpCode in 200..299) {
      val parsed = overpassParser.parseRouteScheme(res.body)
      if (parsed != null) {
        logger.net(
          "Overpass",
          "${res.url} HTTP ${res.httpCode} (${res.latencyMs}мс): прямо ${parsed.forwardStops.size} ост., карта имен ${parsed.stopCoordinatesByName.size}",
        )
      } else {
        logger.warn(
          "Overpass",
          "${res.url} HTTP ${res.httpCode} -> пустая схема для №${route.number}. Ответ[0..150]: ${res.body.preview150()}",
        )
      }
      return parsed
    } else {
      logger.warn(
        "Overpass",
        "${res.url} HTTP ${res.httpCode} (${res.latencyMs}мс) ${res.errorMessage ?: ""} Ответ[0..150]: ${res.body.preview150()}",
      )
      return null
    }
  }

  private suspend fun saveStopsToCache(
    route: TransitRoute,
    forward: List<BusStop>,
    reverse: List<BusStop>,
    sourceLabel: String,
  ) {
    runCatching {
      cachedStopsDao.saveRouteStops(
        CachedRouteStopsEntity(
          routeId = route.id,
          routeNumber = route.number,
          transportType = route.transportType.apiCode,
          forwardStopsJson = CachedRouteStopsEntity.encodeStops(moshi, forward),
          reverseStopsJson = CachedRouteStopsEntity.encodeStops(moshi, reverse),
          sourceLabel = sourceLabel,
        )
      )
    }
  }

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

    ensurePortalSessionAndRoutes()
    val marshId = resolveMarshListId(route)
    val mapUrl = "${CdsApiConfig.URL_MOBILE_MAP}?marshlist=$marshId"

    return try {
      val t0 = System.currentTimeMillis()
      val resp = cdsService.fetchMobileMap(marshListId = marshId)
      val latency = System.currentTimeMillis() - t0
      val body = resp.body()?.string().orEmpty()

      if (!resp.isSuccessful) {
        val errBody = resp.errorBody()?.string().orEmpty().ifBlank { body }
        val msg = "$mapUrl HTTP ${resp.code()} Ответ[0..150]: ${errBody.preview150()}"
        logger.warn("CDS/Map", msg)
        return VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = msg)
      }

      val parsedMap =
        parser.parseMobileMapResponse(
          rawPayload = body,
          routeId = route.id,
          routeNumber = route.number,
          transportType = route.transportType,
        )

      if (parsedMap.isErrorStub) {
        val msg = "$mapUrl вернул заглушку (HTTP ${resp.code()}). Ответ[0..150]: ${body.preview150()}"
        logger.warn("CDS/Map", msg)
        return VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = msg)
      }

      if (parsedMap.vehicles.isNotEmpty()) {
        logger.net(
          "CDS/Live",
          "$mapUrl HTTP ${resp.code()} (${latency}мс) -> ${parsedMap.vehicles.size} борт(ов)",
        )
        return VehicleFetchResult(vehicles = parsedMap.vehicles, isLiveCds = true)
      }

      // Если на странице mobile_map.php обнаружены внутренние PHP-обработчики, опрашиваем их с cookies
      for (ajaxPath in parsedMap.discoveredAjaxPaths) {
        val resolvedUrl = resolveRelativeUrl(ajaxPath)
        val ajaxResp =
          cdsService.fetchDynamicUrl(
            url = resolvedUrl,
            params = mapOf("marshlist" to marshId),
          )
        val ajaxBody = ajaxResp.body()?.string().orEmpty()
        if (ajaxResp.isSuccessful) {
          val ajaxVehicles =
            parser.parseMobileMapResponse(
              rawPayload = ajaxBody,
              routeId = route.id,
              routeNumber = route.number,
              transportType = route.transportType,
            ).vehicles
          if (ajaxVehicles.isNotEmpty()) {
            logger.net("CDS/AJAX", "$resolvedUrl HTTP ${ajaxResp.code()} -> ${ajaxVehicles.size} борт(ов)")
            return VehicleFetchResult(vehicles = ajaxVehicles, isLiveCds = true)
          } else {
            logger.info("CDS/AJAX", "$resolvedUrl HTTP ${ajaxResp.code()} -> 0 бортов. Ответ[0..150]: ${ajaxBody.preview150()}")
          }
        } else {
          logger.warn("CDS/AJAX", "$resolvedUrl HTTP ${ajaxResp.code()} Ответ[0..150]: ${ajaxBody.preview150()}")
        }
      }

      if (parsedMap.isEmptyLineConfirmed || parsedMap.discoveredAjaxPaths.isNotEmpty()) {
        val emptyMsg = "На маршруте №${route.number} сейчас 0 активных бортов (рейсы завершены)"
        logger.info("CDS/Live", "$mapUrl HTTP ${resp.code()} (${latency}мс) -> $emptyMsg")
        return VehicleFetchResult(
          vehicles = emptyList(),
          isLiveCds = true,
          isEmptyLine = true,
          statusMessage = emptyMsg,
        )
      }

      val parseWarn = "$mapUrl HTTP ${resp.code()} -> не найдены координаты. Ответ[0..150]: ${body.preview150()}"
      logger.warn("CDS/Parse", parseWarn)
      VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = parseWarn)
    } catch (e: Exception) {
      val msg = "$mapUrl ошибка: ${e.message ?: e.javaClass.simpleName}"
      logger.error("CDS/Map", msg, e)
      VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = msg)
    }
  }

  private fun resolveMarshListId(route: TransitRoute): String {
    if (!route.cdsInternalId.isNullOrBlank()) return route.cdsInternalId
    val fromPortal =
      portalCachedRoutes.firstOrNull {
        it.transportType == route.transportType && it.number.equals(route.number, ignoreCase = true)
      }?.cdsInternalId
    if (!fromPortal.isNullOrBlank()) return fromPortal
    // Типовой внутренний формат ID в m.cdsvyatka.com (например, Авт 21 -> 1021)
    val digits = route.number.filter { it.isDigit() }.toIntOrNull()
    return if (route.transportType == TransportType.BUS && digits != null && digits < 1000) {
      (1000 + digits).toString()
    } else {
      route.number
    }
  }

  private fun resolveRelativeUrl(path: String): String {
    if (path.startsWith("http://") || path.startsWith("https://")) return path
    val clean = path.trimStart('/')
    return "${CdsApiConfig.BASE_URL}$clean"
  }

  private fun String.preview150(): String =
    replace(Regex("\\s+"), " ").trim().take(150).ifEmpty { "<пустой ответ>" }

  override fun resetEmulation(route: TransitRoute) {
    emulator.reset(route)
    logger.geo("Emulator", "Сброс эмуляции на маршрут №${route.number} (${route.title})")
  }

  override fun stepEmulation(route: TransitRoute, vehicle: VehicleUnit): VehicleUnit =
    emulator.step(route, vehicle)
}
