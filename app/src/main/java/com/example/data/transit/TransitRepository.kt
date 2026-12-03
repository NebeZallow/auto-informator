package com.example.data.transit

import com.example.data.local.db.CachedRouteStopsDao
import com.example.data.local.db.CachedRouteStopsEntity
import com.example.data.logging.AppLogger
import com.example.data.remote.BustimeApiConfig
import com.example.data.remote.BustimeParser
import com.example.data.remote.BustimeRouteLink
import com.example.data.remote.BustimeRoutePageMeta
import com.example.data.remote.BustimeService
import com.example.data.remote.BustimeSocketClient
import com.example.data.remote.BustimeStreamEndpoint
import com.example.data.remote.InMemoryCookieJar
import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassRouteParser
import com.example.data.remote.OverpassRouteScheme
import com.example.domain.model.BusStop
import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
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
  fun closeLiveStreams() {}
}

@Singleton
class TransitRepositoryImpl @Inject constructor(
  private val bustimeService: BustimeService,
  private val bustimeParser: BustimeParser,
  private val bustimeSocketClient: BustimeSocketClient,
  private val cookieJar: InMemoryCookieJar,
  private val overpassClient: OverpassClient,
  private val overpassParser: OverpassRouteParser,
  private val cachedStopsDao: CachedRouteStopsDao,
  private val moshi: Moshi,
  private val catalog: KirovRoutesCatalog,
  private val logger: AppLogger,
) : TransitRepository {

  companion object {
    private const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val CITY_CATALOG_TTL_MS = 5L * 60L * 1000L
    private const val CITY_RETRY_COOLDOWN_MS = 15_000L
  }

  private val cityMutex = Mutex()
  private val routeMetaMutex = Mutex()
  private val scriptMutex = Mutex()

  private val discoveredLinksByKey = ConcurrentHashMap<String, BustimeRouteLink>()
  private val routeMetaCache = ConcurrentHashMap<String, BustimeRoutePageMeta>()
  private val inspectedScriptsCache = ConcurrentHashMap<String, List<BustimeStreamEndpoint>>()

  @Volatile
  private var discoveredCityId: String? = null

  @Volatile
  private var lastCityFetchMillis: Long = 0L

  @Volatile
  private var lastCityAttemptMillis: Long = 0L

  override fun getRoutes(type: TransportType): List<TransitRoute> =
    catalog.getRoutesByType(type)

  override fun closeLiveStreams() {
    bustimeSocketClient.close()
  }

  override suspend fun loadActiveRoutes(type: TransportType): List<TransitRoute> {
    val base = catalog.getRoutesByType(type)
    ensureCityCatalog()
    if (discoveredLinksByKey.isEmpty()) return base

    val merged = LinkedHashMap<String, TransitRoute>()
    base.forEach { r ->
      val link = discoveredLinksByKey[routeKey(r.transportType, r.number)]
      merged[r.number.uppercase()] =
        if (link != null) {
          r.copy(
            title = link.title ?: r.title,
            bustimeSlug = link.slug,
            bustimeBusId = link.busId ?: r.bustimeBusId,
          )
        } else {
          r
        }
    }
    discoveredLinksByKey.values
      .filter { it.transportType == type }
      .forEach { link ->
        val numKey = link.number.uppercase()
        if (!merged.containsKey(numKey)) {
          val idPrefix = if (type == TransportType.TROLLEYBUS) "trolley" else "bus"
          merged[numKey] =
            TransitRoute(
              id = "${idPrefix}_${numKey.lowercase()}",
              number = link.number,
              title = link.title ?: "${type.labelRu} №${link.number}",
              transportType = type,
              stops = base.firstOrNull()?.stops ?: emptyList(),
              bustimeSlug = link.slug,
              bustimeBusId = link.busId,
            )
        }
      }
    return merged.values.toList()
  }

  override suspend fun loadRouteStopScheme(
    route: TransitRoute,
    forceRefresh: Boolean,
  ): RouteStopsSchemeResult {
    // 1. Локальный кэш Room (сохраняет уже загруженные схемы ЦДС / OSM без задержек)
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

    // 2. Пробуем извлечь остановки со страницы маршрута Bustime
    val routeMeta = resolveRoutePageMeta(route, forceRefresh = false).meta
    if (routeMeta != null && routeMeta.stops.size >= 2) {
      val rev = routeMeta.stops.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) }
      val src = "Bustime Киров"
      saveStopsToCache(route, routeMeta.stops, rev, src)
      logger.geo("Stops", "№${route.number}: загружено ${routeMeta.stops.size} ост. с Bustime")
      return RouteStopsSchemeResult(routeMeta.stops, rev, src)
    }

    // 3. Мульти-зеркальный OSM Overpass API
    val fastOverpassScheme = fetchStopsFromOverpass(route)
    if (fastOverpassScheme != null && fastOverpassScheme.forwardStops.size >= 2) {
      saveStopsToCache(route, fastOverpassScheme.forwardStops, fastOverpassScheme.reverseStops, "OSM Overpass")
      return RouteStopsSchemeResult(
        forwardStops = fastOverpassScheme.forwardStops,
        reverseStops = fastOverpassScheme.reverseStops,
        sourceLabel = "OSM Overpass",
      )
    }

    // 4. Сопоставление имён остановок Bustime с координатами остановок Кирова из OSM Overpass
    if (routeMeta != null && routeMeta.stopNamesOnly.isNotEmpty()) {
      val cityCoordsScheme =
        fastOverpassScheme?.takeIf { it.stopCoordinatesByName.isNotEmpty() }
          ?: fetchCityBusStopsFromOverpass()
      if (cityCoordsScheme != null) {
        val matchedStops =
          routeMeta.stopNamesOnly.mapNotNull { stopName ->
            val coords =
              overpassParser.matchCoordinateByName(stopName, cityCoordsScheme.stopCoordinatesByName)
                ?: return@mapNotNull null
            BusStop(
              id = "bustime_osm_${stopName.hashCode()}",
              name = stopName,
              latitude = coords.first,
              longitude = coords.second,
              orderIndex = 0,
            )
          }.mapIndexed { index, stop -> stop.copy(orderIndex = index) }

        if (matchedStops.size >= 2) {
          val rev = matchedStops.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) }
          val src = "Bustime + OSM"
          saveStopsToCache(route, matchedStops, rev, src)
          logger.geo("Stops", "№${route.number}: сопоставлено ${matchedStops.size} ост. Bustime + OSM")
          return RouteStopsSchemeResult(matchedStops, rev, src)
        }
      }
    }

    val fallbackFwd = route.stops
    val fallbackRev = fallbackFwd.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) }
    logger.warn("Stops", "№${route.number}: используется локальный справочник (${fallbackFwd.size} ост.)")
    return RouteStopsSchemeResult(fallbackFwd, fallbackRev, "Локальный справочник")
  }

  override suspend fun fetchVehiclesOnLine(route: TransitRoute): VehicleFetchResult {
    // 1. Индексируем городские ссылки маршрутов Кирова (если ещё не кэшированы)
    if (discoveredLinksByKey.isEmpty()) {
      ensureCityCatalog()
    }

    // 2. Получаем/обновляем метаданные страницы маршрута (city_id, bus_id, AJAX/WebSocket эндпоинты)
    val cachedBefore = routeMetaCache[route.id]
    val metaResolution = resolveRoutePageMeta(route, forceRefresh = cachedBefore == null)
    val meta = metaResolution.meta
    if (meta == null) {
      val errMsg = metaResolution.errorMessage
        ?: "Страница маршрута №${route.number} на ru.busti.me недоступна"
      return VehicleFetchResult(
        vehicles = emptyList(),
        isLiveCds = false,
        statusMessage = errMsg,
      )
    }

    // Если страница маршрута сама отдала свежие встроенные координаты на этом запросе
    if (metaResolution.freshFromNetwork && meta.inlineVehicles.isNotEmpty()) {
      logger.net(
        "Bustime/Inline",
        "${meta.routeUrl} -> ${meta.inlineVehicles.size} борт(ов) (city_id=${meta.cityId ?: "?"}, bus_id=${meta.busId ?: "?"})",
      )
      return VehicleFetchResult(vehicles = meta.inlineVehicles, isLiveCds = true)
    }

    var confirmedEmpty200 = false
    var lastError: String? = null

    // 3. Опрос обнаруженных HTTP /ajax/... эндпоинтов
    val ajaxEndpoints = meta.streamEndpoints.filter { !it.isWebSocket }
    for (endpoint in ajaxEndpoints) {
      val ajaxAttempt = queryAjaxEndpoint(endpoint, meta, route)
      if (ajaxAttempt.vehicles.isNotEmpty()) {
        return VehicleFetchResult(vehicles = ajaxAttempt.vehicles, isLiveCds = true)
      }
      if (ajaxAttempt.confirmedEmpty200) {
        confirmedEmpty200 = true
      }
      if (ajaxAttempt.errorMessage != null) {
        lastError = ajaxAttempt.errorMessage
      }
    }

    // 4. Получение координат через обнаруженный WebSocket / Socket.IO поток
    val wsEndpoints = meta.streamEndpoints.filter { it.isWebSocket }
    for (wsEp in wsEndpoints) {
      val snapshot =
        try {
          bustimeSocketClient.fetchFromStream(
            wsUrl = wsEp.urlOrPath,
            cityId = meta.cityId ?: discoveredCityId,
            busId = meta.busId,
            routeId = route.id,
            routeNumber = route.number,
            transportType = route.transportType,
            refererUrl = meta.routeUrl,
            eventNames = wsEp.eventNames,
          )
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          lastError = "${wsEp.urlOrPath} ошибка WS: ${e.message ?: e.javaClass.simpleName}"
          logger.warn("Bustime/WS", lastError)
          null
        }
      if (snapshot != null && snapshot.vehicles.isNotEmpty()) {
        logger.net(
          "Bustime/WS",
          "${snapshot.wsUrl} -> ${snapshot.vehicles.size} борт(ов) (city_id=${meta.cityId ?: "?"}, bus_id=${meta.busId ?: "?"})",
        )
        return VehicleFetchResult(vehicles = snapshot.vehicles, isLiveCds = true)
      }
    }

    // 5. Если отдельный AJAX/WS не сработал (или мета уже была в кэше), обновляем HTML страницы маршрута
    if (!metaResolution.freshFromNetwork) {
      val refreshed = resolveRoutePageMeta(route, forceRefresh = true)
      val refreshedMeta = refreshed.meta
      if (refreshedMeta != null && refreshedMeta.inlineVehicles.isNotEmpty()) {
        logger.net(
          "Bustime/Page",
          "${refreshedMeta.routeUrl} -> ${refreshedMeta.inlineVehicles.size} борт(ов)",
        )
        return VehicleFetchResult(vehicles = refreshedMeta.inlineVehicles, isLiveCds = true)
      }
      if (refreshed.errorMessage != null) {
        lastError = refreshed.errorMessage
      }
    }

    if (confirmedEmpty200) {
      val emptyMsg = "На маршруте №${route.number} сейчас 0 активных бортов (рейсы завершены)"
      logger.info("Bustime/Live", "${meta.routeUrl} -> $emptyMsg")
      return VehicleFetchResult(
        vehicles = emptyList(),
        isLiveCds = true,
        isEmptyLine = true,
        statusMessage = emptyMsg,
      )
    }

    val wsStatus = bustimeSocketClient.getLastStatus()
    val diagnostic =
      lastError
        ?: wsStatus
        ?: "Маршрут №${route.number} (${meta.routeUrl}, city_id=${meta.cityId ?: "?"}, bus_id=${meta.busId ?: "?"}): живые данные пока не получены"
    logger.warn("Bustime/Live", diagnostic)
    return VehicleFetchResult(
      vehicles = emptyList(),
      isLiveCds = false,
      statusMessage = diagnostic,
    )
  }

  private suspend fun ensureCityCatalog() =
    cityMutex.withLock {
      val now = System.currentTimeMillis()
      if (discoveredLinksByKey.isNotEmpty() && (now - lastCityFetchMillis) < CITY_CATALOG_TTL_MS) {
        return@withLock
      }
      if ((now - lastCityAttemptMillis) < CITY_RETRY_COOLDOWN_MS && lastCityAttemptMillis > 0L) {
        return@withLock
      }
      lastCityAttemptMillis = now

      val url = BustimeApiConfig.KIROV_CITY_URL
      try {
        val t0 = System.currentTimeMillis()
        val resp = bustimeService.fetchPage(url = url, referer = BustimeApiConfig.BASE_URL)
        val dt = System.currentTimeMillis() - t0
        val body = readBodySafe(resp)
        if (resp.isSuccessful) {
          val catalogParsed = bustimeParser.parseCityRoutesHtml(body, url)
          if (!catalogParsed.cityId.isNullOrBlank()) {
            discoveredCityId = catalogParsed.cityId
          }
          if (catalogParsed.routes.isNotEmpty()) {
            catalogParsed.routes.forEach { link ->
              discoveredLinksByKey[routeKey(link.transportType, link.number)] = link
            }
            lastCityFetchMillis = now
          }
          logger.net(
            "Bustime/City",
            "$url HTTP ${resp.code()} (${dt}мс) -> ${catalogParsed.routes.size} марш., city_id=${discoveredCityId ?: "?"}, cookies=${cookieJar.hasSessionCookies(BustimeApiConfig.HOST)}",
          )
        } else {
          logger.warn(
            "Bustime/City",
            "$url HTTP ${resp.code()} (${dt}мс) Ответ[0..200]: ${body.preview(200)}",
          )
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: IOException) {
        logger.warn("Bustime/City", "$url сбой сети: ${e.message ?: e.javaClass.simpleName}")
      } catch (e: Exception) {
        logger.warn("Bustime/City", "$url ошибка: ${e.message ?: e.javaClass.simpleName}")
      }
    }

  private data class RouteMetaResolution(
    val meta: BustimeRoutePageMeta? = null,
    val freshFromNetwork: Boolean = false,
    val errorMessage: String? = null,
  )

  private suspend fun resolveRoutePageMeta(
    route: TransitRoute,
    forceRefresh: Boolean,
  ): RouteMetaResolution =
    routeMetaMutex.withLock {
      if (!forceRefresh) {
        routeMetaCache[route.id]?.let { existing ->
          return@withLock RouteMetaResolution(meta = existing, freshFromNetwork = false)
        }
      }

      val candidateUrls = buildCandidateRouteUrls(route)
      var lastError: String? = null

      for (url in candidateUrls) {
        try {
          val t0 = System.currentTimeMillis()
          val resp = bustimeService.fetchPage(url = url, referer = BustimeApiConfig.KIROV_CITY_URL)
          val dt = System.currentTimeMillis() - t0
          val body = readBodySafe(resp)
          if (!resp.isSuccessful) {
            lastError = "$url HTTP ${resp.code()} Ответ[0..200]: ${body.preview(200)}"
            logger.warn("Bustime/Route", lastError)
            continue
          }

          var parsed =
            bustimeParser.parseRoutePageHtml(
              html = body,
              routePageUrl = url,
              routeId = route.id,
              routeNumber = route.number,
              transportType = route.transportType,
            )

          if (parsed.isErrorPage) {
            lastError = "$url HTTP ${resp.code()} страница ошибки. Ответ[0..200]: ${body.preview(200)}"
            logger.warn("Bustime/Route", lastError)
            continue
          }

          val effectiveCityId = parsed.cityId ?: discoveredCityId
          if (!effectiveCityId.isNullOrBlank()) {
            discoveredCityId = effectiveCityId
          }

          var endpoints = parsed.streamEndpoints
          if (endpoints.isEmpty() && parsed.scriptUrls.isNotEmpty()) {
            endpoints = inspectScriptsForEndpoints(parsed.scriptUrls, url)
          }

          parsed =
            parsed.copy(
              cityId = effectiveCityId,
              busId = parsed.busId ?: route.bustimeBusId,
              streamEndpoints = endpoints,
            )

          routeMetaCache[route.id] = parsed
          logger.net(
            "Bustime/Route",
            "$url HTTP ${resp.code()} (${dt}мс) -> city_id=${parsed.cityId ?: "?"}, bus_id=${parsed.busId ?: "?"}, " +
              "эндпоинтов=${parsed.streamEndpoints.size}, inline=${parsed.inlineVehicles.size}, ост=${parsed.stops.size}",
          )
          return@withLock RouteMetaResolution(meta = parsed, freshFromNetwork = true)
        } catch (e: CancellationException) {
          throw e
        } catch (e: IOException) {
          lastError = "$url сбой сети: ${e.message ?: e.javaClass.simpleName}"
          logger.warn("Bustime/Route", lastError)
        } catch (e: Exception) {
          lastError = "$url ошибка разбора: ${e.message ?: e.javaClass.simpleName}"
          logger.warn("Bustime/Route", lastError)
        }
      }

      RouteMetaResolution(meta = routeMetaCache[route.id], freshFromNetwork = false, errorMessage = lastError)
    }

  private suspend fun inspectScriptsForEndpoints(
    scriptUrls: List<String>,
    refererUrl: String,
  ): List<BustimeStreamEndpoint> =
    scriptMutex.withLock {
      val prioritized =
        scriptUrls.sortedByDescending { u ->
          val l = u.lowercase()
          when {
            l.contains("bustime") || l.contains("bus") || l.contains("app") || l.contains("main") -> 3
            l.contains("map") || l.contains("city") -> 2
            else -> 0
          }
        }.take(2)

      val collected = LinkedHashMap<String, BustimeStreamEndpoint>()
      for (jsUrl in prioritized) {
        val cached = inspectedScriptsCache[jsUrl]
        if (cached != null) {
          cached.forEach { collected["${it.method}:${it.urlOrPath}"] = it }
          continue
        }
        try {
          val resp = bustimeService.fetchPage(
            url = jsUrl,
            referer = refererUrl,
            accept = "*/*",
          )
          val body = readBodySafe(resp)
          if (resp.isSuccessful && body.isNotBlank()) {
            val eps = bustimeParser.extractStreamEndpointsFromText(body, refererUrl)
            inspectedScriptsCache[jsUrl] = eps
            eps.forEach { collected["${it.method}:${it.urlOrPath}"] = it }
            logger.net("Bustime/JS", "$jsUrl HTTP ${resp.code()} -> найдено эндпоинтов: ${eps.size}")
          } else {
            logger.warn("Bustime/JS", "$jsUrl HTTP ${resp.code()} Ответ[0..200]: ${body.preview(200)}")
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          logger.warn("Bustime/JS", "$jsUrl сбой загрузки: ${e.message ?: e.javaClass.simpleName}")
        }
      }
      collected.values.toList()
    }

  private data class AjaxAttemptResult(
    val vehicles: List<VehicleUnit> = emptyList(),
    val confirmedEmpty200: Boolean = false,
    val errorMessage: String? = null,
  )

  private suspend fun queryAjaxEndpoint(
    endpoint: BustimeStreamEndpoint,
    meta: BustimeRoutePageMeta,
    route: TransitRoute,
  ): AjaxAttemptResult {
    val params = LinkedHashMap<String, String>()
    val cityId = meta.cityId ?: discoveredCityId
    val busId = meta.busId ?: route.bustimeBusId
    for (p in endpoint.paramNames) {
      when {
        p.contains("city", ignoreCase = true) && !cityId.isNullOrBlank() -> params[p] = cityId
        p.contains("bus", ignoreCase = true) && !busId.isNullOrBlank() -> params[p] = busId
        p.contains("csrf", ignoreCase = true) && !meta.csrfToken.isNullOrBlank() -> params[p] = meta.csrfToken
      }
    }
    if (!cityId.isNullOrBlank() && !params.containsKey("city_id")) {
      params["city_id"] = cityId
    }
    if (!busId.isNullOrBlank() && !params.containsKey("bus_id")) {
      params["bus_id"] = busId
    }

    val headers = LinkedHashMap<String, String>()
    headers["Referer"] = meta.routeUrl
    headers["Origin"] = BustimeApiConfig.BASE_URL.trimEnd('/')
    headers["X-Requested-With"] = "XMLHttpRequest"
    headers["Accept"] = "application/json, text/javascript, */*; q=0.01"
    val csrfCookie = resolveCsrfFromCookies(meta.routeUrl)
    val effectiveCsrf = meta.csrfToken ?: csrfCookie
    if (!effectiveCsrf.isNullOrBlank()) {
      headers["X-CSRFToken"] = effectiveCsrf
    }

    return try {
      val t0 = System.currentTimeMillis()
      val resp =
        if (endpoint.method.equals("POST", ignoreCase = true)) {
          if (!effectiveCsrf.isNullOrBlank() && !params.containsKey("csrfmiddlewaretoken")) {
            params["csrfmiddlewaretoken"] = effectiveCsrf
          }
          bustimeService.postDynamicForm(
            url = endpoint.urlOrPath,
            fields = params,
            headers = headers,
          )
        } else {
          bustimeService.fetchDynamicGet(
            url = endpoint.urlOrPath,
            params = params,
            headers = headers,
          )
        }
      val dt = System.currentTimeMillis() - t0
      val body = readBodySafe(resp)

      if (!resp.isSuccessful) {
        val err = "${endpoint.method} ${endpoint.urlOrPath} HTTP ${resp.code()} (${dt}мс) Ответ[0..200]: ${body.preview(200)}"
        logger.warn("Bustime/AJAX", err)
        return AjaxAttemptResult(errorMessage = err)
      }

      if (bustimeParser.isErrorStub(body)) {
        val err = "${endpoint.method} ${endpoint.urlOrPath} вернул HTML-ошибку. Ответ[0..200]: ${body.preview(200)}"
        logger.warn("Bustime/AJAX", err)
        return AjaxAttemptResult(errorMessage = err)
      }

      val parsed =
        bustimeParser.parseVehiclesPayload(
          rawPayload = body,
          routeId = route.id,
          routeNumber = route.number,
          transportType = route.transportType,
          targetBusId = busId,
          targetCityId = cityId,
        )

      if (parsed.isNotEmpty()) {
        logger.net(
          "Bustime/AJAX",
          "${endpoint.method} ${endpoint.urlOrPath} HTTP ${resp.code()} (${dt}мс) -> ${parsed.size} борт(ов)",
        )
        return AjaxAttemptResult(vehicles = parsed)
      }

      if (bustimeParser.isExplicitEmptyPayload(body)) {
        logger.info(
          "Bustime/AJAX",
          "${endpoint.method} ${endpoint.urlOrPath} HTTP ${resp.code()} (${dt}мс) -> 0 бортов",
        )
        return AjaxAttemptResult(confirmedEmpty200 = true)
      }

      val unparsedMsg =
        "${endpoint.method} ${endpoint.urlOrPath} HTTP ${resp.code()} -> не найдены координаты. Ответ[0..200]: ${body.preview(200)}"
      logger.warn("Bustime/AJAX", unparsedMsg)
      AjaxAttemptResult(errorMessage = unparsedMsg)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val msg = "${endpoint.method} ${endpoint.urlOrPath} сбой: ${e.message ?: e.javaClass.simpleName}"
      logger.warn("Bustime/AJAX", msg)
      AjaxAttemptResult(errorMessage = msg)
    }
  }

  private fun buildCandidateRouteUrls(route: TransitRoute): List<String> {
    val urls = LinkedHashSet<String>()
    discoveredLinksByKey[routeKey(route.transportType, route.number)]?.url?.let { urls.add(it) }
    route.bustimeSlug?.takeIf { it.isNotBlank() }?.let { slug ->
      urls.add("${BustimeApiConfig.KIROV_CITY_URL}${slug.trim('/')}/")
    }
    catalog.buildBustimeCandidateSlugs(route.number, route.transportType).forEach { slug ->
      urls.add("${BustimeApiConfig.KIROV_CITY_URL}${slug.trim('/')}/")
    }
    return urls.toList()
  }

  private fun resolveCsrfFromCookies(urlStr: String): String? {
    val httpUrl = urlStr.toHttpUrlOrNull() ?: return null
    return cookieJar.loadForRequest(httpUrl)
      .firstOrNull { it.name.equals("csrftoken", ignoreCase = true) }
      ?.value
  }

  private suspend fun fetchStopsFromOverpass(route: TransitRoute): OverpassRouteScheme? {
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
          "${res.url} HTTP ${res.httpCode} -> пустая схема для №${route.number}. Ответ[0..200]: ${res.body.preview(200)}",
        )
      }
      return parsed
    } else {
      logger.warn(
        "Overpass",
        "${res.url} HTTP ${res.httpCode} (${res.latencyMs}мс) ${res.errorMessage ?: ""} Ответ[0..200]: ${res.body.preview(200)}",
      )
      return null
    }
  }

  private suspend fun fetchCityBusStopsFromOverpass(): OverpassRouteScheme? {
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

  private fun routeKey(type: TransportType, number: String): String =
    "${type.apiCode}_${number.trim().uppercase().replace('T', 'Т').replace('K', 'К')}"

  private fun readBodySafe(resp: Response<ResponseBody>): String {
    val body = resp.body()?.string().orEmpty()
    if (body.isNotBlank()) return body
    return resp.errorBody()?.string().orEmpty()
  }

  private fun String.preview(limit: Int): String =
    replace(Regex("\\s+"), " ").trim().take(limit).ifEmpty { "<пустой ответ>" }
}
