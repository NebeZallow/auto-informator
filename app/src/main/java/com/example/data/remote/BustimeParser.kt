package com.example.data.remote

import com.example.domain.model.BusStop
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import com.squareup.moshi.Moshi
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

data class BustimeRouteLink(
  val number: String,
  val transportType: TransportType,
  val slug: String,
  val url: String,
  val title: String? = null,
  val busId: String? = null,
)

data class BustimeCityCatalog(
  val cityId: String? = null,
  val routes: List<BustimeRouteLink> = emptyList(),
)

data class BustimeStreamEndpoint(
  val urlOrPath: String,
  val method: String = "GET",
  val isWebSocket: Boolean = false,
  val paramNames: List<String> = emptyList(),
  val eventNames: List<String> = emptyList(),
)

data class BustimeRoutePageMeta(
  val routeUrl: String,
  val cityId: String? = null,
  val busId: String? = null,
  val csrfToken: String? = null,
  val scriptUrls: List<String> = emptyList(),
  val streamEndpoints: List<BustimeStreamEndpoint> = emptyList(),
  val inlineVehicles: List<VehicleUnit> = emptyList(),
  val stops: List<BusStop> = emptyList(),
  val stopNamesOnly: List<String> = emptyList(),
  val isErrorPage: Boolean = false,
)

/**
 * Парсер HTML-страниц, встроенных JS-переменных, Socket.IO/WebSocket фреймов
 * и JSON/AJAX ответов портала `https://ru.busti.me/kirov/`.
 */
@Singleton
class BustimeParser @Inject constructor(
  private val moshi: Moshi,
) {
  companion object {
    // Границы Кирова и Кировской агломерации для валидации GPS-координат
    private const val MIN_LAT = 57.5
    private const val MAX_LAT = 59.5
    private const val MIN_LON = 48.0
    private const val MAX_LON = 51.5
  }

  private val cityIdPatterns = listOf(
    Regex("""(?:var|let|const)?\s*(?:us_city|city_id|CITY_ID|cityId)\s*[:=]\s*['"]?(\d{1,6})['"]?"""),
    Regex("""["'](?:us_city|city_id|cityId)["']\s*[:=]\s*['"]?(\d{1,6})['"]?"""),
    Regex("""data-city(?:-id)?\s*=\s*['"](\d{1,6})['"]""", RegexOption.IGNORE_CASE),
    Regex("""/ajax/[^"'\s]*?city_id=(\d{1,6})"""),
  )

  private val busIdPatterns = listOf(
    Regex("""(?:var|let|const)?\s*(?:us_bus|bus_id|BUS_ID|busId)\s*[:=]\s*['"]?(\d{1,8})['"]?"""),
    Regex("""["'](?:us_bus|bus_id|busId)["']\s*[:=]\s*['"]?(\d{1,8})['"]?"""),
    Regex("""data-bus(?:-id)?\s*=\s*['"](\d{1,8})['"]""", RegexOption.IGNORE_CASE),
    Regex("""ru\.bustime\.[a-zA-Z0-9_]*__(\d{1,8})"""),
  )

  private val csrfPatterns = listOf(
    Regex("""(?:csrfmiddlewaretoken|csrftoken|csrf_token|X-CSRFToken|us_token)\s*[:=]\s*['"]([A-Za-z0-9_\-]{12,128})['"]"""),
    Regex("""<input[^>]*name=['"]csrfmiddlewaretoken['"][^>]*value=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
    Regex("""<meta[^>]*name=['"]csrf-token['"][^>]*content=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
  )

  private val routeAnchorRegex = Regex(
    """<a\b([^>]*?)href\s*=\s*['"]([^'"]*?(?:/kirov/)?(bus|trolleybus|trolley)-([^/'?"#]+)(?:/[^'"]*)?)['"]([^>]*)>(.*?)</a>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
  )

  private val scriptSrcRegex = Regex(
    """<script\b[^>]*src\s*=\s*['"]([^'"]+)['"]""",
    RegexOption.IGNORE_CASE,
  )

  private val socketUrlRegex = Regex(
    """(?:wss?://[^\s'"`<>)]+|io(?:\.connect)?\s*\(\s*['"]([^'"]+)['"]|['"](/socket\.io/?[^'"]*)['"]|['"](/ws/?[^'"]*)['"])""",
    RegexOption.IGNORE_CASE,
  )

  private val ajaxCallRegex = Regex(
    """(?:\$\.(get|post|getJSON)\s*\(\s*['"]([^'"]+)['"]|\$\.ajax\s*\(\s*\{[^}]*?url\s*:\s*['"]([^'"]+)['"][^}]*?\}|fetch\s*\(\s*['"]([^'"]+)['"]|['"](/ajax/[^'"\s)]+)['"]|['"](/api/[^'"\s)]+)['"])""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
  )

  private val roomOrEventRegex = Regex(
    """['"]((?:ru\.bustime\.[a-zA-Z0-9_]+|bdata|allevents|bus_events|subscribe|join))['"]""",
  )

  private val inlineVarRegex = Regex(
    """(?:var|let|const|window\.)\s*(bdata|allevents|buses|vehicles|markers)\s*=\s*(\{.*?\}|\[.*?\])\s*;""",
    setOf(RegexOption.DOT_MATCHES_ALL),
  )

  private val stopsVarRegex = Regex(
    """(?:var|let|const|window\.)\s*(stops|nstations|stations|bus_stops|route_stops)\s*=\s*(\{.*?\}|\[.*?\])\s*;""",
    setOf(RegexOption.DOT_MATCHES_ALL),
  )

  private val dataStopAnchorRegex = Regex(
    """<(?:a|li|div|tr|span)\b([^>]*data-lat\s*=\s*['"]([0-9.]+)['"][^>]*data-lon\s*=\s*['"]([0-9.]+)['"][^>]*)>(.*?)</(?:a|li|div|tr|span)>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
  )

  private val htmlTagRegex = Regex("<[^>]+>")

  fun parseCityRoutesHtml(
    html: String,
    baseCityUrl: String = BustimeApiConfig.KIROV_CITY_URL,
  ): BustimeCityCatalog {
    val cityId = extractFirstGroup(cityIdPatterns, html)
    val byKey = LinkedHashMap<String, BustimeRouteLink>()

    for (m in routeAnchorRegex.findAll(html)) {
      val preAttrs = m.groupValues[1]
      val rawHref = m.groupValues[2].trim()
      val kindRaw = m.groupValues[3].lowercase()
      val rawSuffix = m.groupValues[4].trim()
      val postAttrs = m.groupValues[5]
      val innerHtml = m.groupValues[6]

      val type =
        if (kindRaw.startsWith("trolley")) TransportType.TROLLEYBUS else TransportType.BUS
      val normalizedNumber = normalizeRouteNumber(rawSuffix, type) ?: continue
      val slug = "$kindRaw-$rawSuffix"
      val absoluteUrl = resolveUrl(baseCityUrl, rawHref)
      val combinedAttrs = "$preAttrs $postAttrs"
      val inlineBusId =
        Regex("""data-(?:bus-)?id\s*=\s*['"](\d+)['"]""", RegexOption.IGNORE_CASE)
          .find(combinedAttrs)?.groupValues?.getOrNull(1)
      val titleAttr =
        Regex("""title\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
          .find(combinedAttrs)?.groupValues?.getOrNull(1)
      val cleanText =
        innerHtml.replace(htmlTagRegex, " ").replace(Regex("\\s+"), " ").trim()
          .takeIf { it.isNotBlank() && it.length > normalizedNumber.length + 2 }

      val dedupKey = "${type.apiCode}_${normalizedNumber.uppercase()}"
      if (!byKey.containsKey(dedupKey)) {
        byKey[dedupKey] =
          BustimeRouteLink(
            number = normalizedNumber,
            transportType = type,
            slug = slug,
            url = if (absoluteUrl.endsWith("/")) absoluteUrl else "$absoluteUrl/",
            title = titleAttr ?: cleanText,
            busId = inlineBusId,
          )
      }
    }

    return BustimeCityCatalog(
      cityId = cityId,
      routes = byKey.values.toList(),
    )
  }

  fun parseRoutePageHtml(
    html: String,
    routePageUrl: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): BustimeRoutePageMeta {
    val lower = html.lowercase()
    val isErr =
      html.isBlank() ||
        lower.contains("404 not found") ||
        lower.contains("страница не найдена") ||
        (lower.contains("cloudflare") && lower.contains("attention required"))

    val cityId = extractFirstGroup(cityIdPatterns, html)
    val busId = extractFirstGroup(busIdPatterns, html)
    val csrfToken = extractFirstGroup(csrfPatterns, html)

    val scriptUrls =
      scriptSrcRegex.findAll(html)
        .mapNotNull { m ->
          val src = m.groupValues[1].trim()
          if (src.isBlank()) return@mapNotNull null
          val l = src.lowercase()
          if (l.contains("yandex") || l.contains("google") || l.contains("gtag") ||
            l.contains("vk.com") || l.contains("ads") || l.contains("doubleclick")
          ) {
            return@mapNotNull null
          }
          resolveUrl(routePageUrl, src)
        }
        .distinct()
        .toList()

    val streamEndpoints = extractStreamEndpointsFromText(html, routePageUrl)

    val inlineVehicles = mutableListOf<VehicleUnit>()
    for (match in inlineVarRegex.findAll(html)) {
      val jsonText = match.groupValues[2].trim()
      val parsed =
        parseVehiclesPayload(
          rawPayload = jsonText,
          routeId = routeId,
          routeNumber = routeNumber,
          transportType = transportType,
          targetBusId = busId,
          targetCityId = cityId,
        )
      if (parsed.isNotEmpty()) {
        inlineVehicles.addAll(parsed)
      }
    }

    val parsedStops = parseStopsFromRouteHtml(html)

    return BustimeRoutePageMeta(
      routeUrl = routePageUrl,
      cityId = cityId,
      busId = busId,
      csrfToken = csrfToken,
      scriptUrls = scriptUrls,
      streamEndpoints = streamEndpoints,
      inlineVehicles = inlineVehicles.distinctBy { it.id },
      stops = parsedStops.first,
      stopNamesOnly = parsedStops.second,
      isErrorPage = isErr,
    )
  }

  fun extractStreamEndpointsFromText(
    text: String,
    baseUrl: String = BustimeApiConfig.KIROV_CITY_URL,
  ): List<BustimeStreamEndpoint> {
    val found = LinkedHashMap<String, BustimeStreamEndpoint>()
    val events =
      roomOrEventRegex.findAll(text)
        .map { it.groupValues[1] }
        .distinct()
        .toList()

    // 1. WebSocket / Socket.IO endpoints
    for (m in socketUrlRegex.findAll(text)) {
      val candidate =
        m.groupValues.drop(1).firstOrNull { it.isNotBlank() }
          ?: m.value.trim().trim('\'', '"')
      if (candidate.isBlank()) continue
      val resolved =
        if (candidate.startsWith("ws://", ignoreCase = true) ||
          candidate.startsWith("wss://", ignoreCase = true)
        ) {
          candidate
        } else {
          toWebSocketUrl(resolveUrl(baseUrl, candidate))
        }
      if (!found.containsKey("WS:$resolved")) {
        found["WS:$resolved"] =
          BustimeStreamEndpoint(
            urlOrPath = resolved,
            method = "WS",
            isWebSocket = true,
            eventNames = events,
          )
      }
    }

    // 2. HTTP AJAX / JSON endpoints
    for (m in ajaxCallRegex.findAll(text)) {
      val jqMethod = m.groupValues[1].uppercase()
      val rawUrl =
        m.groupValues[2].ifBlank {
          m.groupValues[3].ifBlank {
            m.groupValues[4].ifBlank {
              m.groupValues[5].ifBlank { m.groupValues[6] }
            }
          }
        }.trim()
      if (rawUrl.isBlank()) continue

      val clean = rawUrl.substringBefore("?").trim()
      val lower = clean.lowercase()
      val isRelevant =
        lower.contains("/ajax/") ||
          lower.contains("/api/") ||
          lower.contains("bdata") ||
          lower.contains("allevents") ||
          lower.contains("bus") ||
          lower.contains("vehicle") ||
          lower.contains("gps") ||
          lower.contains("city") ||
          lower.contains("online")
      if (!isRelevant) continue
      if (lower.endsWith(".css") || lower.endsWith(".png") || lower.endsWith(".svg") ||
        lower.endsWith(".jpg") || lower.endsWith(".woff2") || lower.endsWith(".ico")
      ) {
        continue
      }

      val resolved = resolveUrl(baseUrl, clean)
      val method =
        when {
          jqMethod == "POST" -> "POST"
          m.value.contains("POST", ignoreCase = true) -> "POST"
          else -> "GET"
        }
      val queryParams =
        rawUrl.substringAfter("?", "")
          .split("&")
          .mapNotNull { it.substringBefore("=").trim().takeIf { k -> k.isNotBlank() } }

      val key = "$method:$resolved"
      if (!found.containsKey(key)) {
        found[key] =
          BustimeStreamEndpoint(
            urlOrPath = resolved,
            method = method,
            isWebSocket = false,
            paramNames = queryParams,
            eventNames = events,
          )
      }
    }

    return found.values.toList()
  }

  fun parseVehiclesPayload(
    rawPayload: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
    targetBusId: String? = null,
    targetCityId: String? = null,
  ): List<VehicleUnit> {
    val trimmed = rawPayload.trim()
    if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true) || trimmed == "[]" || trimmed == "{}") {
      return emptyList()
    }

    val candidatesToParse = mutableListOf<String>()

    // Socket.IO frame: e.g. `42["bdata", {...}]` or `42/ns,["allevents", "{...}"]`
    if (trimmed.startsWith("42") || trimmed.startsWith("43")) {
      val bracketIdx = trimmed.indexOf('[')
      if (bracketIdx >= 0) {
        val frameArray = trimmed.substring(bracketIdx)
        val parsedFrame = parseJsonAny(frameArray) as? List<*>
        if (parsedFrame != null) {
          for (elem in parsedFrame) {
            when (elem) {
              is Map<*, *>, is List<*> -> {
                val collected = extractVehiclesFromAny(
                  node = elem,
                  routeId = routeId,
                  routeNumber = routeNumber,
                  transportType = transportType,
                  targetBusId = targetBusId,
                )
                if (collected.isNotEmpty()) return collected
              }
              is String -> {
                val s = elem.trim()
                if (s.startsWith("{") || s.startsWith("[")) {
                  candidatesToParse.add(s)
                }
              }
            }
          }
        }
      }
    }

    candidatesToParse.add(trimmed)

    for (jsonStr in candidatesToParse) {
      val root = parseJsonAny(jsonStr) ?: continue
      val vehicles =
        extractVehiclesFromAny(
          node = root,
          routeId = routeId,
          routeNumber = routeNumber,
          transportType = transportType,
          targetBusId = targetBusId,
          targetCityId = targetCityId,
        )
      if (vehicles.isNotEmpty()) {
        return vehicles.distinctBy { it.id }
      }
    }

    return emptyList()
  }

  fun isExplicitEmptyPayload(rawPayload: String): Boolean {
    val t = rawPayload.trim()
    if (t == "[]" || t == "{}" || t.equals("null", ignoreCase = true)) return true
    val root = parseJsonAny(t) as? Map<*, *> ?: return false
    val keys = listOf("bdata", "allevents", "buses", "vehicles", "data", "items", "markers")
    val nested = keys.firstNotNullOfOrNull { root[it] } ?: return root.isEmpty()
    return when (nested) {
      is List<*> -> nested.isEmpty()
      is Map<*, *> -> nested.isEmpty()
      else -> false
    }
  }

  fun isErrorStub(rawPayload: String): Boolean {
    val t = rawPayload.trim()
    if (t.isEmpty()) return false
    val l = t.lowercase()
    return l.contains("<html") && (l.contains("404") || l.contains("500") || l.contains("bad gateway") ||
      l.contains("forbidden") || l.contains("cloudflare"))
  }

  private fun parseStopsFromRouteHtml(html: String): Pair<List<BusStop>, List<String>> {
    val stops = mutableListOf<BusStop>()
    val namesOnly = mutableListOf<String>()

    // 1. JSON / JS variables containing stops coordinates
    for (match in stopsVarRegex.findAll(html)) {
      val jsonText = match.groupValues[2].trim()
      val parsed = parseJsonAny(jsonText) ?: continue
      val list =
        when (parsed) {
          is List<*> -> parsed
          is Map<*, *> -> parsed.values.toList()
          else -> emptyList()
        }
      list.forEachIndexed { idx, item ->
        val m = item as? Map<*, *> ?: return@forEachIndexed
        val name =
          stringField(m, "name", "n", "title", "stop_name", "label")
            ?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
        val lat = doubleField(m, "lat", "latitude", "y", "point_y")
        val lon = doubleField(m, "lon", "lng", "longitude", "x", "point_x")
        if (lat != null && lon != null && isValidKirovCoord(lat, lon)) {
          stops += BusStop(
            id = "bustime_${stringField(m, "id", "stop_id") ?: idx}",
            name = name,
            latitude = lat,
            longitude = lon,
            orderIndex = stops.size,
          )
        } else {
          namesOnly += name
        }
      }
      if (stops.size >= 2) break
    }

    // 2. HTML stop anchors with data-lat / data-lon
    if (stops.size < 2) {
      for (m in dataStopAnchorRegex.findAll(html)) {
        val lat = m.groupValues[2].toDoubleOrNull() ?: continue
        val lon = m.groupValues[3].toDoubleOrNull() ?: continue
        if (!isValidKirovCoord(lat, lon)) continue
        val rawName =
          m.groupValues[4].replace(htmlTagRegex, " ").replace(Regex("\\s+"), " ").trim()
        if (rawName.length >= 2) {
          stops += BusStop(
            id = "bustime_dom_${stops.size}",
            name = rawName,
            latitude = lat,
            longitude = lon,
            orderIndex = stops.size,
          )
        }
      }
    }

    return stops.distinctBy { "${it.name}_${it.latitude}_${it.longitude}" }
      .mapIndexed { i, s -> s.copy(orderIndex = i) } to namesOnly.distinct()
  }

  private fun extractVehiclesFromAny(
    node: Any?,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
    targetBusId: String? = null,
    targetCityId: String? = null,
    depth: Int = 0,
  ): List<VehicleUnit> {
    if (node == null || depth > 5) return emptyList()
    val now = System.currentTimeMillis()
    val results = mutableListOf<VehicleUnit>()

    when (node) {
      is List<*> -> {
        node.forEachIndexed { idx, item ->
          when (item) {
            is Map<*, *> -> {
              mapToVehicle(
                map = item,
                index = idx,
                routeId = routeId,
                routeNumber = routeNumber,
                transportType = transportType,
                targetBusId = targetBusId,
                now = now,
              )?.let(results::add)
                ?: results.addAll(
                  extractVehiclesFromAny(
                    item,
                    routeId,
                    routeNumber,
                    transportType,
                    targetBusId,
                    targetCityId,
                    depth + 1,
                  )
                )
            }
            is List<*> -> {
              results.addAll(
                extractVehiclesFromAny(
                  item,
                  routeId,
                  routeNumber,
                  transportType,
                  targetBusId,
                  targetCityId,
                  depth + 1,
                )
              )
            }
          }
        }
      }

      is Map<*, *> -> {
        // Сначала проверяем, не является ли сам объект единицей транспорта
        val direct =
          mapToVehicle(
            map = node,
            index = 0,
            routeId = routeId,
            routeNumber = routeNumber,
            transportType = transportType,
            targetBusId = targetBusId,
            now = now,
          )
        if (direct != null) {
          return listOf(direct)
        }

        // Если в ответе есть вложенный блок с ключом targetBusId (как в Bustime `bdata` / `allevents`)
        val containerKeys = listOf("bdata", "allevents", "buses", "vehicles", "data", "items", "markers", "points", "state")
        for (key in containerKeys) {
          val child = node[key] ?: continue
          val parsedChild =
            extractVehiclesFromAny(
              node = child,
              routeId = routeId,
              routeNumber = routeNumber,
              transportType = transportType,
              targetBusId = targetBusId,
              targetCityId = targetCityId,
              depth = depth + 1,
            )
          if (parsedChild.isNotEmpty()) return parsedChild
        }

        // Если объект проиндексирован по bus_id (`{"12345": [...]}`)
        if (!targetBusId.isNullOrBlank()) {
          val busBucket = node[targetBusId] ?: node[targetBusId.toIntOrNull()]
          if (busBucket != null) {
            val fromBucket =
              extractVehiclesFromAny(
                node = busBucket,
                routeId = routeId,
                routeNumber = routeNumber,
                transportType = transportType,
                targetBusId = targetBusId,
                targetCityId = targetCityId,
                depth = depth + 1,
              )
            if (fromBucket.isNotEmpty()) return fromBucket
          }
        }

        // Иначе обходим значения карты (`{"gosnum_or_uid": {lat, lon, ...}}`)
        var idx = 0
        for ((k, v) in node) {
          val keyStr = k?.toString().orEmpty()
          // Пропускаем чужие bus_id бакеты, если ключ — числовой route/bus_id, не равный targetBusId
          if (!targetBusId.isNullOrBlank() &&
            keyStr.all { it.isDigit() } &&
            keyStr != targetBusId &&
            (v is List<*> || (v is Map<*, *> && !hasCoordKeys(v)))
          ) {
            continue
          }
          if (v is Map<*, *>) {
            val mapped =
              mapToVehicle(
                map = v,
                index = idx++,
                routeId = routeId,
                routeNumber = routeNumber,
                transportType = transportType,
                targetBusId = targetBusId,
                fallbackKeyId = keyStr.takeIf { it.isNotBlank() },
                now = now,
              )
            if (mapped != null) {
              results.add(mapped)
            } else {
              results.addAll(
                extractVehiclesFromAny(
                  v,
                  routeId,
                  routeNumber,
                  transportType,
                  targetBusId,
                  targetCityId,
                  depth + 1,
                )
              )
            }
          } else if (v is List<*>) {
            results.addAll(
              extractVehiclesFromAny(
                v,
                routeId,
                routeNumber,
                transportType,
                targetBusId,
                targetCityId,
                depth + 1,
              )
            )
          }
        }
      }
    }

    return results
  }

  private fun mapToVehicle(
    map: Map<*, *>,
    index: Int,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
    targetBusId: String?,
    fallbackKeyId: String? = null,
    now: Long,
  ): VehicleUnit? {
    // Если объект явно указывает другой bus_id (например в общем потоке allevents), отфильтровываем
    val itemBusId = stringField(map, "bus_id", "bus", "route_id", "b")
    if (!targetBusId.isNullOrBlank() && !itemBusId.isNullOrBlank() &&
      itemBusId != targetBusId && !itemBusId.equals(routeNumber, ignoreCase = true)
    ) {
      return null
    }

    val rawLat = doubleField(map, "lat", "latitude", "y", "py", "coord_y", "gps_lat") ?: return null
    val rawLon = doubleField(map, "lon", "lng", "longitude", "x", "px", "coord_x", "gps_lon") ?: return null

    val (lat, lon) =
      when {
        isValidKirovCoord(rawLat, rawLon) -> rawLat to rawLon
        isValidKirovCoord(rawLon, rawLat) -> rawLon to rawLat
        else -> return null
      }

    val id =
      stringField(map, "u", "uid", "id", "vehicle_id", "bort_id", "t")
        ?: fallbackKeyId
        ?: "${routeId}_$index"
    val gosnum = stringField(map, "gosnum", "g", "gos_num", "plate", "number", "reg", "bort", "board", "label", "name")
    val garage = stringField(map, "garag", "garage", "num", "k")

    val displayBoard =
      when {
        !gosnum.isNullOrBlank() && !garage.isNullOrBlank() && gosnum != garage ->
          "$gosnum (борт $garage)"
        !gosnum.isNullOrBlank() -> gosnum
        !garage.isNullOrBlank() -> "Борт $garage"
        else -> "Борт #$id"
      }

    val speed =
      (doubleField(map, "speed", "s", "spd", "v", "vel") ?: 0.0)
        .coerceIn(0.0, 140.0)
    val heading =
      ((doubleField(map, "azimuth", "heading", "dir", "d", "angle", "course", "a", "cog") ?: 0.0) % 360.0 + 360.0) % 360.0

    return VehicleUnit(
      id = id,
      boardNumber = displayBoard,
      garageNumber = garage ?: id,
      routeId = routeId,
      routeNumber = routeNumber,
      transportType = transportType,
      latitude = lat,
      longitude = lon,
      speedKmh = speed,
      headingDeg = heading,
      updatedAtMillis = now,
    )
  }

  private fun hasCoordKeys(map: Map<*, *>): Boolean =
    listOf("lat", "latitude", "y", "py").any { map.containsKey(it) } &&
      listOf("lon", "lng", "longitude", "x", "px").any { map.containsKey(it) }

  private fun parseJsonAny(raw: String): Any? =
    try {
      moshi.adapter(Any::class.java).fromJson(raw)
    } catch (_: Exception) {
      null
    }

  private fun extractFirstGroup(patterns: List<Regex>, text: String): String? {
    for (p in patterns) {
      val m = p.find(text)
      val g = m?.groupValues?.getOrNull(1)?.trim()
      if (!g.isNullOrBlank()) return g
    }
    return null
  }

  private fun normalizeRouteNumber(rawSuffix: String, type: TransportType): String? {
    val clean = rawSuffix.trim().trim('/').uppercase()
      .replace('K', 'К')
      .replace('T', 'Т')
    if (clean.isBlank()) return null
    return if (type == TransportType.TROLLEYBUS) {
      if (clean.startsWith("Т")) clean else "Т$clean"
    } else {
      clean
    }
  }

  private fun resolveUrl(base: String, ref: String): String {
    val trimmed = ref.trim()
    if (trimmed.startsWith("http://", ignoreCase = true) ||
      trimmed.startsWith("https://", ignoreCase = true) ||
      trimmed.startsWith("ws://", ignoreCase = true) ||
      trimmed.startsWith("wss://", ignoreCase = true)
    ) {
      return trimmed
    }
    if (trimmed.startsWith("//")) {
      return "https:$trimmed"
    }
    return try {
      URI(base).resolve(trimmed).toString()
    } catch (_: Exception) {
      BustimeApiConfig.BASE_URL.trimEnd('/') + "/" + trimmed.trimStart('/')
    }
  }

  private fun toWebSocketUrl(httpUrl: String): String =
    when {
      httpUrl.startsWith("https://", ignoreCase = true) -> "wss://" + httpUrl.substring(8)
      httpUrl.startsWith("http://", ignoreCase = true) -> "ws://" + httpUrl.substring(7)
      else -> httpUrl
    }

  private fun isValidKirovCoord(lat: Double, lon: Double): Boolean =
    lat in MIN_LAT..MAX_LAT && lon in MIN_LON..MAX_LON

  private fun stringField(map: Map<*, *>, vararg keys: String): String? {
    for (k in keys) {
      val v = map[k]?.toString()?.trim()
      if (!v.isNullOrBlank() && !v.equals("null", ignoreCase = true)) return v
    }
    return null
  }

  private fun doubleField(map: Map<*, *>, vararg keys: String): Double? {
    for (k in keys) {
      val raw = map[k] ?: continue
      when (raw) {
        is Number -> return raw.toDouble()
        is String -> raw.replace(',', '.').trim().toDoubleOrNull()?.let { return it }
      }
    }
    return null
  }
}
