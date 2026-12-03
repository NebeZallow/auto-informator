package com.example.data.remote

import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import com.squareup.moshi.Moshi
import org.jsoup.Jsoup
import javax.inject.Inject

data class CdsStopRef(
  val code: String,
  val name: String,
)

data class MobileMapParseResult(
  val vehicles: List<VehicleUnit> = emptyList(),
  val discoveredAjaxPaths: List<String> = emptyList(),
  val isErrorStub: Boolean = false,
  val isEmptyLineConfirmed: Boolean = false,
)

/**
 * HTML/JS/JSON-парсер страниц `https://m.cdsvyatka.com/` на базе Jsoup и Moshi:
 * 1. Главная страница (`select` с маршрутами `Авт 21` -> `marshlist=1021`).
 * 2. Страница остановок (`marsh_stops.php?marshlist=...` -> `StopSelect` / `busstop`).
 * 3. Мобильная карта (`mobile_map.php?marshlist=...`) и её внутренние PHP/AJAX-обработчики.
 */
class CdsResponseParser @Inject constructor(
  private val moshi: Moshi,
) {

  fun isErrorStub(body: String): Boolean {
    val lower = body.lowercase()
    return lower.contains("что-то пошло не так") ||
      lower.contains("ой.") ||
      lower.contains("access denied") ||
      lower.contains("forbidden")
  }

  /**
   * Парсинг главной страницы `https://m.cdsvyatka.com/` через Jsoup:
   * извлекает `<select>` с маршрутами («Авт 21», «Тролл Т1») и внутренние ID (`value="1021"`).
   */
  fun parseRoutesFromPortalHtml(html: String): List<TransitRoute> {
    if (html.isBlank() || isErrorStub(html)) return emptyList()

    val doc = Jsoup.parse(html)
    val options =
      doc.select("select[name*=marsh] option, select#marshlist option, select option")

    val routes = mutableListOf<TransitRoute>()
    val seenKeys = HashSet<String>()

    for (option in options) {
      val internalId = option.attr("value").trim()
      val label = option.text().trim()
      if (internalId.isBlank() || internalId == "0" || internalId == "-1") continue
      if (label.isBlank() || label.contains("выберите", ignoreCase = true)) continue

      val isTrolley =
        label.contains("трол", ignoreCase = true) ||
          label.startsWith("Т", ignoreCase = false) && label.drop(1).trim().firstOrNull()?.isDigit() == true
      val type = if (isTrolley) TransportType.TROLLEYBUS else TransportType.BUS

      val extractedNumber = extractRouteNumber(label, type) ?: continue
      val dedupKey = "${type.apiCode}_${extractedNumber.uppercase()}"
      if (!seenKeys.add(dedupKey)) continue

      routes +=
        TransitRoute(
          id = "${type.apiCode}_${extractedNumber.lowercase()}",
          number = extractedNumber,
          title = label,
          transportType = type,
          stops = emptyList(),
          cdsInternalId = internalId,
        )
    }
    return routes
  }

  /**
   * Парсинг `https://m.cdsvyatka.com/marsh_stops.php?marshlist=<ID>` через Jsoup:
   * извлекает список остановок и их коды из `StopSelect` / `busstop`.
   */
  fun parseMarshStopsHtml(html: String): List<CdsStopRef> {
    if (html.isBlank() || isErrorStub(html)) return emptyList()
    val doc = Jsoup.parse(html)
    val result = mutableListOf<CdsStopRef>()
    val seen = HashSet<String>()

    val options =
      doc.select("select#StopSelect option, select[name=StopSelect] option, select[name*=busstop] option, select option")
    for (option in options) {
      val code = option.attr("value").trim()
      val name = option.text().trim()
      if (code.isBlank() || code == "0" || code == "-1") continue
      if (name.isBlank() || name.contains("выберите", ignoreCase = true)) continue
      if (seen.add(name.lowercase())) {
        result += CdsStopRef(code = code, name = name)
      }
    }

    if (result.isEmpty()) {
      val links = doc.select("a[href*=busstop], a[href*=StopSelect]")
      for (link in links) {
        val href = link.attr("href")
        val code = Regex("""(?:busstop|StopSelect)=([^&]+)""").find(href)?.groupValues?.getOrNull(1).orEmpty()
        val name = link.text().trim()
        if (name.isNotBlank() && seen.add(name.lowercase())) {
          result += CdsStopRef(code = code.ifBlank { name }, name = name)
        }
      }
    }
    return result
  }

  /**
   * Разбирает ответ `mobile_map.php?marshlist=<ID>` (HTML/JS или JSON):
   * вытаскивает координаты бортов, а также URL внутренних PHP/AJAX-скриптов на странице карты.
   */
  fun parseMobileMapResponse(
    rawPayload: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): MobileMapParseResult {
    val trimmed = rawPayload.trim()
    if (trimmed.isEmpty()) return MobileMapParseResult()
    if (isErrorStub(trimmed)) {
      return MobileMapParseResult(isErrorStub = true)
    }

    // Если это чистый JSON, сразу парсим борта
    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
      val vehicles = parseVehiclesJson(trimmed, routeId, routeNumber, transportType)
      return MobileMapParseResult(
        vehicles = vehicles,
        isEmptyLineConfirmed = vehicles.isEmpty(),
      )
    }

    val doc = Jsoup.parse(trimmed)
    val scriptsText = doc.select("script").joinToString("\n") { it.data() }
    val searchCorpus = if (scriptsText.isNotBlank()) scriptsText else trimmed

    // 1. Поиск URL внутренних AJAX/PHP обработчиков в JS коде страницы
    val ajaxPaths = extractAjaxUrls(searchCorpus)

    // 2. Попытка извлечь встроенный JSON-массив машин
    val embeddedJsonVehicles =
      extractEmbeddedJsonArrays(searchCorpus).flatMap { json ->
        parseVehiclesJson(json, routeId, routeNumber, transportType)
      }
    if (embeddedJsonVehicles.isNotEmpty()) {
      return MobileMapParseResult(
        vehicles = embeddedJsonVehicles,
        discoveredAjaxPaths = ajaxPaths,
      )
    }

    // 3. Попытка извлечь Leaflet / Yandex / Google Maps маркеры из JS-кода
    val jsMarkerVehicles =
      parseJsMarkers(searchCorpus, routeId, routeNumber, transportType)
    if (jsMarkerVehicles.isNotEmpty()) {
      return MobileMapParseResult(
        vehicles = jsMarkerVehicles,
        discoveredAjaxPaths = ajaxPaths,
      )
    }

    val hasMapContainer =
      doc.select("#map, #YMapsID, .ymaps-map, .leaflet-container").isNotEmpty() ||
        searchCorpus.contains("marsh", ignoreCase = true) ||
        ajaxPaths.isNotEmpty()

    return MobileMapParseResult(
      vehicles = emptyList(),
      discoveredAjaxPaths = ajaxPaths,
      isEmptyLineConfirmed = hasMapContainer && ajaxPaths.isEmpty(),
    )
  }

  fun parseVehiclesJson(
    rawJson: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): List<VehicleUnit> {
    val parsedRoot =
      runCatching { moshi.adapter(Any::class.java).fromJson(rawJson) }.getOrNull()
        ?: return emptyList()

    val rawList: List<*> =
      when (parsedRoot) {
        is List<*> -> parsedRoot
        is Map<*, *> -> {
          (parsedRoot["buses"]
            ?: parsedRoot["vehicles"]
            ?: parsedRoot["anims"]
            ?: parsedRoot["data"]
            ?: parsedRoot["items"]
            ?: parsedRoot["cars"]
            ?: parsedRoot["features"]) as? List<*> ?: emptyList<Any>()
        }
        else -> emptyList<Any>()
      }

    val result = mutableListOf<VehicleUnit>()
    rawList.forEachIndexed { index, element ->
      val item = element as? Map<*, *> ?: return@forEachIndexed
      val geometry = item["geometry"] as? Map<*, *>
      val coords = geometry?.get("coordinates") as? List<*>
      val properties = item["properties"] as? Map<*, *> ?: item

      val lat =
        item.optDoubleAny("lat", "Lat", "latitude", "y", "coord_y")
          ?: (coords?.getOrNull(1) as? Number)?.toDouble()
          ?: (coords?.getOrNull(0) as? Number)?.toDouble()?.takeIf { it in 55.0..62.0 }
      val lon =
        item.optDoubleAny("lon", "Lon", "lng", "longitude", "x", "coord_x")
          ?: (coords?.getOrNull(0) as? Number)?.toDouble()?.takeIf { it in 45.0..55.0 }
          ?: (coords?.getOrNull(1) as? Number)?.toDouble()?.takeIf { it in 45.0..55.0 }

      if (lat == null || lon == null || lat !in 55.0..62.0 || lon !in 45.0..55.0) {
        return@forEachIndexed
      }

      val gosNum = properties.optStringAny("gosnum", "gos_num", "plate", "bort", "board", "name", "hintContent")
      val garageNum = properties.optStringAny("garag", "garage", "gar_num", "tabnum", "id")
      val displayBoard =
        when {
          gosNum != null && garageNum != null && gosNum != garageNum -> "$gosNum (гар. №$garageNum)"
          gosNum != null -> gosNum
          garageNum != null -> "Борт №$garageNum"
          else -> "Борт №${index + 1}"
        }

      val speed = properties.optDoubleAny("speed", "Speed", "spd") ?: 0.0
      val heading = properties.optDoubleAny("azimuth", "course", "dir", "heading", "angle") ?: 0.0
      val id = properties.optStringAny("id", "uid", "ts_id", "garag") ?: "$routeId-$displayBoard"

      result +=
        VehicleUnit(
          id = id,
          boardNumber = displayBoard,
          garageNumber = garageNum,
          routeId = routeId,
          routeNumber = routeNumber,
          transportType = transportType,
          latitude = lat,
          longitude = lon,
          speedKmh = speed,
          headingDeg = heading,
          updatedAtMillis = System.currentTimeMillis(),
          isSimulated = false,
        )
    }
    return result
  }

  private fun extractAjaxUrls(script: String): List<String> {
    val urls = LinkedHashSet<String>()
    val regex = Regex("""['"]([a-zA-Z0-9_./-]+\.php(?:\?[^'"]*)?)['"]""")
    regex.findAll(script).forEach { match ->
      val candidate = match.groupValues[1].trim()
      if (!candidate.contains("mobile_map.php") && !candidate.contains("marsh_stops.php")) {
        urls += candidate
      }
    }
    return urls.toList()
  }

  private fun extractEmbeddedJsonArrays(script: String): List<String> {
    val list = mutableListOf<String>()
    val namedPattern =
      Regex("""(?:buses|vehicles|anims|cars|markers)\s*[:=]\s*(\[\s*\{.*?\}\s*\])""", RegexOption.DOT_MATCHES_ALL)
    namedPattern.findAll(script).forEach { m -> list += m.groupValues[1] }
    return list
  }

  private fun parseJsMarkers(
    script: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): List<VehicleUnit> {
    val result = mutableListOf<VehicleUnit>()
    // Ищем координаты вида [58.5973, 49.6631] или (58.5973, 49.6631) в контексте маркеров на карте Кирова
    val coordRegex =
      Regex("""(?:marker|Placemark|LatLng|addBus|setPosition)\s*\(\s*\[?\s*(58\.\d+)\s*,\s*(49\.\d+)\s*]?(?:[^;\n]{0,160})""", RegexOption.IGNORE_CASE)
    coordRegex.findAll(script).forEachIndexed { idx, match ->
      val lat = match.groupValues[1].toDoubleOrNull() ?: return@forEachIndexed
      val lon = match.groupValues[2].toDoubleOrNull() ?: return@forEachIndexed
      val snippet = match.value
      val plateMatch = Regex("""['"]([А-ЯA-Z]\s*\d{3}\s*[А-ЯA-Z]{2}\s*\d{2,3}|[^'"]{3,24})['"]""").find(snippet)
      val board = plateMatch?.groupValues?.getOrNull(1)?.trim() ?: "Борт №${idx + 1}"
      val azimuth =
        Regex("""(?:azimuth|course|dir|angle)\s*[:=]\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
          .find(snippet)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0

      result +=
        VehicleUnit(
          id = "${routeId}_js_$idx",
          boardNumber = board,
          routeId = routeId,
          routeNumber = routeNumber,
          transportType = transportType,
          latitude = lat,
          longitude = lon,
          speedKmh = 0.0,
          headingDeg = azimuth,
          updatedAtMillis = System.currentTimeMillis(),
          isSimulated = false,
        )
    }
    return result
  }

  private fun extractRouteNumber(label: String, type: TransportType): String? {
    val trimmed = label.trim()
    val numRegex = Regex("""(?:Авт\.?|Тролл\.?|Троллейбус|Автобус)?\s*([КкKkТтTt]?\d+[А-Яа-яA-Za-z]?)""", RegexOption.IGNORE_CASE)
    val rawToken = numRegex.find(trimmed)?.groupValues?.getOrNull(1)?.uppercase() ?: return null
    return if (type == TransportType.TROLLEYBUS && rawToken.firstOrNull()?.isDigit() == true) {
      "Т$rawToken"
    } else {
      rawToken
    }
  }

  private fun Map<*, *>.optDoubleAny(vararg keys: String): Double? {
    for (key in keys) {
      val raw = this[key] ?: continue
      val parsed =
        when (raw) {
          is Number -> raw.toDouble()
          is String -> raw.replace(',', '.').toDoubleOrNull()
          else -> null
        }
      if (parsed != null && !parsed.isNaN()) return parsed
    }
    return null
  }

  private fun Map<*, *>.optStringAny(vararg keys: String): String? {
    for (key in keys) {
      val raw = this[key] ?: continue
      val value = raw.toString().trim()
      if (value.isNotEmpty() && value != "null") return value
    }
    return null
  }
}
