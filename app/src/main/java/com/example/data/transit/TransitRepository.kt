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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.IOException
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
  suspend fun loadActiveRoutes(type: TransportType): List<TransitRoute>
  suspend fun loadRouteStopScheme(route: TransitRoute, forceRefresh: Boolean = false): RouteStopsSchemeResult
  suspend fun fetchVehiclesOnLine(route: TransitRoute): VehicleFetchResult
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
  private val logger: AppLogger,
) : TransitRepository {

  companion object {
    private const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val PORTAL_RETRY_COOLDOWN_MS = 10_000L
  }

  private val portalMutex = Mutex()
  private val portalCachedRoutes = mutableListOf<TransitRoute>()

  @Volatile
  private var activeBaseUrl: String = CdsApiConfig.BASE_URL

  @Volatile
  private var lastPortalAttemptMillis: Long = 0L

  @Volatile
  private var loggedFirstMarkerRaw200: Boolean = false

  @Volatile
  private var loggedNonEmptyMarkerRaw200: Boolean = false

  override fun getRoutes(type: TransportType): List<TransitRoute> =
    catalog.getRoutesByType(type)

  private fun cdsEndpoint(path: String): String {
    val clean = path.trimStart('/')
    return "${activeBaseUrl}$clean"
  }

  /**
   * Выполняет запрос к `m.cdsvyatka.com` с защитой от кратковременного разрыва/таймаута
   * и резервным переключением HTTPS -> HTTP при блокировке порта 443.
   * [path] может быть как относительным путём (`mobile_map.php`), так и абсолютным URL.
   */
  private suspend fun executeCdsCall(
    path: String,
    call: suspend (fullUrl: String, baseUrl: String) -> Response<ResponseBody>,
  ): Response<ResponseBody> {
    val clean =
      if (path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true)) {
        val afterScheme = path.substringAfter("://")
        val slashIndex = afterScheme.indexOf('/')
        if (slashIndex >= 0) afterScheme.substring(slashIndex + 1) else ""
      } else {
        path.trimStart('/')
      }
    val primaryBase = activeBaseUrl
    val primaryUrl = "$primaryBase$clean"
    var lastException: IOException? = null

    try {
      return call(primaryUrl, primaryBase)
    } catch (e: CancellationException) {
      throw e
    } catch (e: IOException) {
      lastException = e
    }

    delay(300L)

    // Повтор на резервном протоколе (http://m.cdsvyatka.com/... при отказе :443) или повторная попытка
    val altBase =
      if (primaryBase.startsWith("https://", ignoreCase = true)) {
        CdsApiConfig.FALLBACK_HTTP_BASE_URL
      } else {
        CdsApiConfig.BASE_URL
      }
    val altUrl = "$altBase$clean"
    return try {
      val resp = call(altUrl, altBase)
      if (activeBaseUrl != altBase) {
        activeBaseUrl = altBase
        logger.info("CDS/Net", "Переключение базового протокола ЦДС на $altBase")
      }
      resp
    } catch (e: CancellationException) {
      throw e
    } catch (e: IOException) {
      // Оба протокола недоступны — фиксируем в ошибке обе попытки, чтобы журнал показывал реальную причину
      throw IOException(
        "Не удалось подключиться ни по HTTPS, ни по HTTP: " +
          "$primaryUrl (${lastException?.message ?: lastException?.javaClass?.simpleName}); " +
          "$altUrl (${e.message ?: e.javaClass.simpleName})",
        lastException ?: e,
      )
    }
  }

  private suspend fun ensurePortalSessionAndRoutes(): List<TransitRoute> =
    portalMutex.withLock {
      val now = System.currentTimeMillis()
      if (cookieJar.hasSessionCookies() && portalCachedRoutes.isNotEmpty()) {
        return@withLock portalCachedRoutes
      }
      if (cookieJar.hasSessionCookies() && (now - lastPortalAttemptMillis) < 30_000L) {
        return@withLock portalCachedRoutes
      }
      if ((now - lastPortalAttemptMillis) < PORTAL_RETRY_COOLDOWN_MS && lastPortalAttemptMillis > 0L) {
        return@withLock portalCachedRoutes
      }
      lastPortalAttemptMillis = now

      val usedUrl = cdsEndpoint("")
      return@withLock try {
        val t0 = System.currentTimeMillis()
        val resp =
          executeCdsCall("") { fullUrl, _ ->
            cdsService.fetchMainPortal(fullUrl)
          }
        val dt = System.currentTimeMillis() - t0
        val body = resp.body()?.string().orEmpty()
        if (resp.isSuccessful) {
          val parsed = parser.parseRoutesFromPortalHtml(body).toMutableList()
          if (parsed.isEmpty()) {
            val subpages = parser.extractPortalRouteSubpages(body)
            for (sub in subpages) {
              val subUrl = resolveRelativeUrl(sub)
              val subResp =
                try {
                  executeCdsCall(subUrl) { fullUrl, _ ->
                    cdsService.fetchDynamicUrl(url = fullUrl)
                  }
                } catch (e: CancellationException) {
                  throw e
                } catch (_: Exception) {
                  null
                } ?: continue
              if (subResp.isSuccessful) {
                val subBody = subResp.body()?.string().orEmpty()
                val subRoutes = parser.parseRoutesFromPortalHtml(subBody)
                if (subRoutes.isNotEmpty()) {
                  parsed.addAll(subRoutes)
                  logger.net("CDS/Portal", "$subUrl HTTP ${subResp.code()} -> найдено ${subRoutes.size} марш.")
                  break
                }
              }
            }
          }
          if (parsed.isNotEmpty()) {
            portalCachedRoutes.clear()
            portalCachedRoutes.addAll(parsed)
            logger.net(
              "CDS/Portal",
              "${cdsEndpoint("")} HTTP ${resp.code()} (${dt}мс) -> ${parsed.size} марш., cookies=${cookieJar.hasSessionCookies()}",
            )
          } else {
            logger.info(
              "CDS/Portal",
              "${cdsEndpoint("")} HTTP ${resp.code()} (${dt}мс), cookies=${cookieJar.hasSessionCookies()} -> используется встроенный справочник ID ЦДС",
            )
          }
          parsed
        } else {
          val errText = resp.errorBody()?.string().orEmpty().ifBlank { body }
          logger.warn("CDS/Portal", "$usedUrl HTTP ${resp.code()} Ответ[0..150]: ${errText.preview(150)}")
          emptyList()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: IOException) {
        logger.warn(
          "CDS/Portal",
          "$usedUrl недоступен (${e.message ?: e.javaClass.simpleName}) — используется встроенный справочник ID",
        )
        emptyList()
      } catch (e: Exception) {
        logger.warn("CDS/Portal", "$usedUrl сбой: ${e.message ?: e.javaClass.simpleName}")
        emptyList()
      }
    }

  /**
   * Принудительно сбрасывает cookies и переустанавливает PHP-сессию через главную страницу.
   * Вызывается, когда `mobile_map.php` отклоняет запрос заглушкой (`fail`/`ой.` и т.п.).
   */
  private suspend fun forcePortalResession() {
    cookieJar.clear()
    portalMutex.withLock {
      portalCachedRoutes.clear()
      lastPortalAttemptMillis = 0L
    }
    ensurePortalSessionAndRoutes()
    logger.net("CDS/Portal", "Сессия ЦДС переустановлена (cookies=${cookieJar.hasSessionCookies()})")
  }

  override suspend fun loadActiveRoutes(type: TransportType): List<TransitRoute> {
    val base = catalog.getRoutesByType(type)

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
      val cached =
        try {
          cachedStopsDao.getRouteStops(route.id)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        }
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

    ensurePortalSessionAndRoutes()
    val marshId = resolveMarshListId(route)
    require(marshId.isNotBlank()) {
      "Пустой marsh_list ID для загрузки схемы остановок маршрута №${route.number}"
    }

    // Шаг 1: Активируем маршрут в сессии PHP (POST mobile_map.php)
    try {
      executeCdsCall("mobile_map.php") { fullUrl, base ->
        cdsService.postMobileMap(
          url = fullUrl,
          marshList = marshId,
          marshUnderscore = marshId,
          referer = base,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
    }

    // Шаг 3: Запрос схемы остановок из prepare_scheme_track.php с непустым marsh_list=<ID>
    val trackStops = fetchSchemeTrackFromCds(marshId, route)
    if (trackStops.size >= 2) {
      val rev = trackStops.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) }
      val src = "ЦДС prepare_scheme_track"
      saveStopsToCache(route, trackStops, rev, src)
      logger.geo("Stops", "№${route.number}: загружено ${trackStops.size} ост. из prepare_scheme_track.php")
      return RouteStopsSchemeResult(trackStops, rev, src)
    }

    // Список имен остановок с marsh_stops.php + быстрый запрос связей маршрута из Overpass (зеркала + timeout 10с)
    val cdsStops = fetchMarshStopsFromCds(marshId)
    val fastOverpassScheme = fetchStopsFromOverpass(route)

    if (fastOverpassScheme != null && fastOverpassScheme.forwardStops.size >= 2) {
      saveStopsToCache(route, fastOverpassScheme.forwardStops, fastOverpassScheme.reverseStops, "OSM Overpass")
      return RouteStopsSchemeResult(
        forwardStops = fastOverpassScheme.forwardStops,
        reverseStops = fastOverpassScheme.reverseStops,
        sourceLabel = "OSM Overpass",
      )
    }

    if (cdsStops.isNotEmpty()) {
      val cityCoordsScheme =
        fastOverpassScheme?.takeIf { it.stopCoordinatesByName.isNotEmpty() }
          ?: fetchCityBusStopsFromOverpass()
      if (cityCoordsScheme != null) {
        val matchedStops =
          cdsStops.mapNotNull { stopRef ->
            val coords =
              overpassParser.matchCoordinateByName(stopRef.name, cityCoordsScheme.stopCoordinatesByName)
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
    }

    val fallbackFwd = route.stops
    val fallbackRev = fallbackFwd.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) }
    logger.warn("Stops", "№${route.number}: используется локальный справочник (${fallbackFwd.size} ост.)")
    return RouteStopsSchemeResult(fallbackFwd, fallbackRev, "Локальный справочник")
  }

  private suspend fun fetchSchemeTrackFromCds(marshId: String, route: TransitRoute): List<BusStop> {
    require(marshId.isNotBlank()) {
      "Пустой marsh_list ID при вызове prepare_scheme_track.php"
    }
    val urlPost = cdsEndpoint("prepare_scheme_track.php")
    val attempts: List<Pair<String, suspend () -> Response<ResponseBody>>> =
      listOf(
        "POST $urlPost (marsh_list=$marshId)" to {
          executeCdsCall("prepare_scheme_track.php") { fullUrl, base ->
            cdsService.postPrepareSchemeTrack(
              url = fullUrl,
              marshUnderscore = marshId,
              marshList = marshId,
              referer = "${base}mobile_map.php",
            )
          }
        },
        "GET $urlPost?marsh_list=$marshId" to {
          executeCdsCall("prepare_scheme_track.php") { fullUrl, base ->
            cdsService.getPrepareSchemeTrack(
              url = fullUrl,
              marshUnderscore = marshId,
              marshList = marshId,
              referer = "${base}mobile_map.php",
            )
          }
        },
      )

    for ((label, call) in attempts) {
      try {
        val resp = call()
        val body = resp.body()?.string().orEmpty()
        if (resp.isSuccessful) {
          val stops = parser.parseSchemeTrackStops(body)
          logger.net(
            "CDS/Scheme",
            "$label HTTP ${resp.code()} -> ${stops.size} ост. Ответ[0..150]: ${body.preview(150)}",
          )
          if (stops.size >= 2) return stops
        } else {
          val err = resp.errorBody()?.string().orEmpty().ifBlank { body }
          logger.warn("CDS/Scheme", "$label HTTP ${resp.code()} Ответ[0..150]: ${err.preview(150)}")
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        logger.warn("CDS/Scheme", "$label сбой для №${route.number}: ${e.message}")
      }
    }
    return emptyList()
  }

  private suspend fun fetchMarshStopsFromCds(marshId: String): List<CdsStopRef> {
    require(marshId.isNotBlank()) { "Пустой marsh_list ID при вызове marsh_stops.php" }
    val endpoint = cdsEndpoint("marsh_stops.php")
    val fullUrl = "$endpoint?marshlist=$marshId"
    return try {
      val t0 = System.currentTimeMillis()
      val resp =
        executeCdsCall("marsh_stops.php") { endpointUrl, _ ->
          cdsService.fetchMarshStops(url = endpointUrl, marshListId = marshId, marshUnderscore = marshId)
        }
      val dt = System.currentTimeMillis() - t0
      val body = resp.body()?.string().orEmpty()
      if (resp.isSuccessful) {
        val stops = parser.parseMarshStopsHtml(body)
        if (stops.isNotEmpty()) {
          logger.net("CDS/Stops", "$fullUrl HTTP ${resp.code()} (${dt}мс) -> ${stops.size} ост.")
        } else {
          logger.warn(
            "CDS/Stops",
            "$fullUrl HTTP ${resp.code()} -> 0 ост. Ответ[0..150]: ${body.preview(150)}",
          )
        }
        stops
      } else {
        val err = resp.errorBody()?.string().orEmpty().ifBlank { body }
        logger.warn("CDS/Stops", "$fullUrl HTTP ${resp.code()} Ответ[0..150]: ${err.preview(150)}")
        emptyList()
      }
    } catch (e: CancellationException) {
      throw e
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
          "${res.url} HTTP ${res.httpCode} (${res.latencyMs}мс): прямо ${parsed.forwardStops.size} ост., обрат ${parsed.reverseStops.size} ост.",
        )
      } else {
        logger.warn(
          "Overpass",
          "${res.url} HTTP ${res.httpCode} -> пустая схема для №${route.number}. Ответ[0..150]: ${res.body.preview(150)}",
        )
      }
      return parsed
    } else {
      logger.warn(
        "Overpass",
        "${res.url} HTTP ${res.httpCode} (${res.latencyMs}мс) ${res.errorMessage ?: ""} Ответ[0..150]: ${res.body.preview(150)}",
      )
      return null
    }
  }

  private suspend fun fetchCityBusStopsFromOverpass(): com.example.data.remote.OverpassRouteScheme? {
    val ql = overpassParser.buildCityBusStopsQuery()
    val res = overpassClient.executeQuery(ql)
    return if (res.httpCode in 200..299) {
      overpassParser.parseRouteScheme(res.body)
    } else {
      null
    }
  }

  private suspend fun saveStopsToCache(
    route: TransitRoute,
    forward: List<BusStop>,
    reverse: List<BusStop>,
    sourceLabel: String,
  ) {
    try {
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
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
    }
  }

  override suspend fun fetchVehiclesOnLine(route: TransitRoute): VehicleFetchResult {
    ensurePortalSessionAndRoutes()
    val marshId = resolveMarshListId(route)
    require(marshId.isNotBlank()) {
      "Параметр marsh_list не может быть пустым (маршрут №${route.number})"
    }

    val mapPostLabel = "${cdsEndpoint("mobile_map.php")} [marsh_list=$marshId]"

    // Шаг 1: POST mobile_map.php с FormBody (marshlist=<ID>, marsh_list=<ID>) для установки маршрута в сессию PHP
    suspend fun postMobileMapOnce(): Triple<Response<ResponseBody>, String, Long> {
      val t0 = System.currentTimeMillis()
      var resp =
        executeCdsCall("mobile_map.php") { fullUrl, base ->
          cdsService.postMobileMap(
            url = fullUrl,
            marshList = marshId,
            marshUnderscore = marshId,
            referer = base,
          )
        }
      if (!resp.isSuccessful) {
        resp =
          executeCdsCall("mobile_map.php") { fullUrl, _ ->
            cdsService.fetchMobileMap(
              url = fullUrl,
              marshListId = marshId,
              marshUnderscore = marshId,
            )
          }
      }
      val latency = System.currentTimeMillis() - t0
      val body = resp.body()?.string().orEmpty()
      return Triple(resp, body, latency)
    }

    return try {
      var (mapResp, mapBody, latency) = postMobileMapOnce()

      if (!mapResp.isSuccessful) {
        val errBody = mapResp.errorBody()?.string().orEmpty().ifBlank { mapBody }
        val msg = "$mapPostLabel HTTP ${mapResp.code()} Ответ[0..150]: ${errBody.preview(150)}"
        logger.warn("CDS/Map", msg)
        return VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = msg)
      }

      var parsedMap =
        parser.parseMobileMapResponse(
          rawPayload = mapBody,
          routeId = route.id,
          routeNumber = route.number,
          transportType = route.transportType,
        )

      if (parsedMap.isErrorStub) {
        // Сервер отклонил запрос заглушкой («fail», «ой.»…) — обычно это протухшая/отсутствующая
        // PHP-сессия. Переустанавливаем сессию через главную страницу и повторяем шаг 1 один раз.
        logger.net("CDS/Map", "$mapPostLabel вернул заглушку — переустановка сессии ЦДС и повтор")
        forcePortalResession()
        val retry = postMobileMapOnce()
        mapResp = retry.first
        mapBody = retry.second
        latency = retry.third
        parsedMap =
          parser.parseMobileMapResponse(
            rawPayload = mapBody,
            routeId = route.id,
            routeNumber = route.number,
            transportType = route.transportType,
          )
      }

      if (!mapResp.isSuccessful) {
        val errBody = mapResp.errorBody()?.string().orEmpty().ifBlank { mapBody }
        val msg = "$mapPostLabel HTTP ${mapResp.code()} Ответ[0..150]: ${errBody.preview(150)}"
        logger.warn("CDS/Map", msg)
        return VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = msg)
      }

      if (parsedMap.isErrorStub) {
        val msg = "$mapPostLabel вернул заглушку (HTTP ${mapResp.code()}). Ответ[0..150]: ${mapBody.preview(150)}"
        logger.warn("CDS/Map", msg)
        return VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = msg)
      }

      if (parsedMap.vehicles.isNotEmpty()) {
        logger.net("CDS/Live", "$mapPostLabel HTTP ${mapResp.code()} (${latency}мс) -> ${parsedMap.vehicles.size} борт(ов)")
        return VehicleFetchResult(vehicles = parsedMap.vehicles, isLiveCds = true)
      }

      // Шаг 2: Запрос координат машин через prepare_marker_buss.php (POST FormBody + GET с непустым marsh_list=<ID>)
      val markerAttempt = queryPrepareMarkerBuss(marshId, route)
      if (markerAttempt.vehicles.isNotEmpty()) {
        return VehicleFetchResult(vehicles = markerAttempt.vehicles, isLiveCds = true)
      }

      // Дополнительно опрашиваем другие обнаруженные AJAX-обработчики из JS кода mobile_map.php
      var anyAjaxConfirmedEmpty = markerAttempt.confirmedEmpty200
      for (endpoint in parsedMap.discoveredAjaxEndpoints) {
        if (endpoint.cleanPath.equals("prepare_marker_buss.php", ignoreCase = true) ||
          endpoint.cleanPath.equals("prepare_scheme_track.php", ignoreCase = true)
        ) {
          continue
        }
        val resolvedUrl = resolveRelativeUrl(endpoint.cleanPath)
        val params =
          endpoint.paramNames
            .filter { it.isNotBlank() }
            .associateWith { marshId }
            .ifEmpty { mapOf("marsh_list" to marshId, "marshlist" to marshId) }

        val ajaxResp =
          if (endpoint.method.equals("GET", ignoreCase = true)) {
            executeCdsCall(resolvedUrl) { fullUrl, base ->
              cdsService.fetchDynamicUrl(url = fullUrl, params = params, referer = "${base}mobile_map.php")
            }
          } else {
            executeCdsCall(resolvedUrl) { fullUrl, base ->
              cdsService.postDynamicUrl(url = fullUrl, params = params, referer = "${base}mobile_map.php")
            }
          }
        val ajaxBody = ajaxResp.body()?.string().orEmpty()
        if (ajaxResp.isSuccessful) {
          val ajaxVehicles =
            parser.parseVehiclesPayload(
              rawPayload = ajaxBody,
              routeId = route.id,
              routeNumber = route.number,
              transportType = route.transportType,
            )
          if (ajaxVehicles.isNotEmpty()) {
            logger.net("CDS/AJAX", "${endpoint.method} $resolvedUrl HTTP ${ajaxResp.code()} -> ${ajaxVehicles.size} борт(ов)")
            return VehicleFetchResult(vehicles = ajaxVehicles, isLiveCds = true)
          } else if (!parser.isErrorStub(ajaxBody)) {
            anyAjaxConfirmedEmpty = true
            logger.info("CDS/AJAX", "${endpoint.method} $resolvedUrl HTTP ${ajaxResp.code()} -> 0 бортов. Ответ[0..150]: ${ajaxBody.preview(150)}")
          }
        } else {
          val err = ajaxResp.errorBody()?.string().orEmpty().ifBlank { ajaxBody }
          logger.warn("CDS/AJAX", "${endpoint.method} $resolvedUrl HTTP ${ajaxResp.code()} Ответ[0..150]: ${err.preview(150)}")
        }
      }

      if (anyAjaxConfirmedEmpty || parsedMap.isEmptyLineConfirmed) {
        val emptyMsg = "На маршруте №${route.number} сейчас 0 активных бортов (рейсы завершены)"
        logger.info("CDS/Live", "$mapPostLabel (${latency}мс) -> $emptyMsg")
        return VehicleFetchResult(
          vehicles = emptyList(),
          isLiveCds = true,
          isEmptyLine = true,
          statusMessage = emptyMsg,
        )
      }

      val lastMsg =
        markerAttempt.lastErrorMessage
          ?: "$mapPostLabel HTTP ${mapResp.code()} -> не удалось получить координаты. Ответ[0..150]: ${mapBody.preview(150)}"
      VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = lastMsg)
    } catch (e: CancellationException) {
      throw e
    } catch (e: IOException) {
      val msg =
        "Сервер m.cdsvyatka.com не отвечает (${e.message ?: e.javaClass.simpleName}). Проверьте интернет-соединение или VPN."
      logger.warn("CDS/Map", "$mapPostLabel: $msg")
      VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = msg)
    } catch (e: Exception) {
      val msg = "$mapPostLabel ошибка: ${e.message ?: e.javaClass.simpleName}"
      logger.warn("CDS/Map", msg)
      VehicleFetchResult(vehicles = emptyList(), isLiveCds = false, statusMessage = msg)
    }
  }

  private data class MarkerAttemptResult(
    val vehicles: List<VehicleUnit> = emptyList(),
    val confirmedEmpty200: Boolean = false,
    val lastErrorMessage: String? = null,
  )

  private suspend fun queryPrepareMarkerBuss(
    marshId: String,
    route: TransitRoute,
  ): MarkerAttemptResult {
    require(marshId.isNotBlank()) {
      "Запрещён вызов prepare_marker_buss.php с пустым marsh_list!"
    }
    val baseUrl = cdsEndpoint("prepare_marker_buss.php")
    val attempts: List<Pair<String, suspend () -> Response<ResponseBody>>> =
      listOf(
        "POST $baseUrl (marsh_list=$marshId)" to {
          executeCdsCall("prepare_marker_buss.php") { fullUrl, base ->
            cdsService.postPrepareMarkerBuss(
              url = fullUrl,
              marshUnderscore = marshId,
              marshList = marshId,
              referer = "${base}mobile_map.php",
            )
          }
        },
        "GET $baseUrl?marsh_list=$marshId" to {
          executeCdsCall("prepare_marker_buss.php") { fullUrl, base ->
            cdsService.getPrepareMarkerBuss(
              url = fullUrl,
              marshUnderscore = marshId,
              marshList = marshId,
              referer = "${base}mobile_map.php",
            )
          }
        },
      )

    var confirmedEmpty = false
    var lastErr: String? = null

    for ((label, call) in attempts) {
      try {
        val t0 = System.currentTimeMillis()
        val resp = call()
        val dt = System.currentTimeMillis() - t0
        val body = resp.body()?.string().orEmpty()
        if (resp.isSuccessful) {
          val trimmed = body.trim()
          val isNonEmptyData =
            trimmed.isNotEmpty() && !trimmed.equals("null", ignoreCase = true) && trimmed != "[]" && trimmed != "{}"
          if (!loggedFirstMarkerRaw200 || (isNonEmptyData && !loggedNonEmptyMarkerRaw200)) {
            loggedFirstMarkerRaw200 = true
            if (isNonEmptyData) loggedNonEmptyMarkerRaw200 = true
            logger.net(
              "CDS/MarkerRaw",
              "$label HTTP ${resp.code()} (${dt}мс) Сырой ответ[0..300]: ${body.preview(300)}",
            )
          }

          if (parser.isErrorStub(body)) {
            lastErr = "$label вернул заглушку. Ответ[0..150]: ${body.preview(150)}"
            logger.warn("CDS/Marker", lastErr)
            continue
          }

          val parsed =
            parser.parseVehiclesPayload(
              rawPayload = body,
              routeId = route.id,
              routeNumber = route.number,
              transportType = route.transportType,
            )
          if (parsed.isNotEmpty()) {
            logger.net("CDS/Live", "$label HTTP ${resp.code()} (${dt}мс) -> ${parsed.size} борт(ов)")
            return MarkerAttemptResult(vehicles = parsed, confirmedEmpty200 = false)
          }
          confirmedEmpty = true
          logger.info("CDS/Marker", "$label HTTP ${resp.code()} (${dt}мс) -> 0 бортов. Ответ[0..150]: ${body.preview(150)}")
        } else {
          val err = resp.errorBody()?.string().orEmpty().ifBlank { body }
          lastErr = "$label HTTP ${resp.code()} Ответ[0..150]: ${err.preview(150)}"
          logger.warn("CDS/Marker", lastErr)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        lastErr = "$label сбой: ${e.message ?: e.javaClass.simpleName}"
        logger.warn("CDS/Marker", lastErr)
      }
    }

    return MarkerAttemptResult(
      vehicles = emptyList(),
      confirmedEmpty200 = confirmedEmpty,
      lastErrorMessage = lastErr,
    )
  }

  private fun resolveMarshListId(route: TransitRoute): String {
    val fromPortal =
      portalCachedRoutes.firstOrNull {
        it.transportType == route.transportType && it.number.equals(route.number, ignoreCase = true)
      }?.cdsInternalId
    if (!fromPortal.isNullOrBlank()) return fromPortal.trim()
    if (!route.cdsInternalId.isNullOrBlank()) return route.cdsInternalId.trim()
    return catalog.resolveFallbackCdsId(route.number, route.transportType)
  }

  private fun resolveRelativeUrl(path: String): String {
    if (path.startsWith("http://") || path.startsWith("https://")) return path
    val clean = path.trimStart('/')
    return "${activeBaseUrl}$clean"
  }

  private fun String.preview(limit: Int): String =
    replace(Regex("\\s+"), " ").trim().take(limit).ifEmpty { "<пустой ответ>" }
}
