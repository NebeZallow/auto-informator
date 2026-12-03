package com.example.data.remote

import com.example.domain.model.BusStop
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

data class DiscoveredAjaxEndpoint(
  val cleanPath: String,
  val method: String = "POST",
  val paramNames: List<String> = listOf("marsh_list", "marshlist"),
)

data class MobileMapParseResult(
  val vehicles: List<VehicleUnit> = emptyList(),
  val discoveredAjaxEndpoints: List<DiscoveredAjaxEndpoint> = emptyList(),
  val isErrorStub: Boolean = false,
  val isEmptyLineConfirmed: Boolean = false,
)

/**
 * Универсальный HTML/JS/JSON/CSV-парсер портала `https://m.cdsvyatka.com/` на базе Jsoup и Moshi:
 * 1. Главная страница (все `<option>`, `<a href>`, кнопки `onclick`, `data-*`, JS-вставки маршрутов).
 * 2. Страница `mobile_map.php`: точное извлечение AJAX-вызовов (`fetch`/`$.ajax`/`$.post`/`$.get`) без пустых query.
 * 3. Ответы `prepare_marker_buss.php` и `prepare_scheme_track.php` (JSON-объекты, массивы, GeoJSON, строки, JS-маркеры).
 */
class CdsResponseParser @Inject constructor(
  private val moshi: Moshi,
) {

  fun isErrorStub(body: String): Boolean {
    val lower = body.lowercase()
    if (lower.contains("что-то пошло не так") ||
      lower.contains("ой.") ||
      lower.contains("access denied") ||
      lower.contains("forbidden")
    ) {
      return true
    }
    // Точное совпадение тела ответа: сервер отклоняет запрос (нет PHP-сессии / сбой обработчика)
    val trimmed = body.trim()
    return trimmed.equals("fail", ignoreCase = true) ||
      trimmed.equals("false", ignoreCase = true) ||
      trimmed.equals("error", ignoreCase = true)
  }

  /** Ищет скорость вида «38 км/ч», «38km/h», «spd:38» среди текстовых токенов. */
  private fun extractSpeedFromTokens(tokens: Iterable<String>): Double? =
    tokens.firstNotNullOfOrNull { token ->
      Regex(
        """(\d+(?:[.,]\d+)?)\s*(?:км/ч|км\.?\s*/\s*ч|km\s*/\s*h|kmh)""",
        RegexOption.IGNORE_CASE,
      ).find(token)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
    }

  /**
   * Парсит главную страницу (и дополнительные разделы `m.cdsvyatka.com`):
   * сканирует `<option>`, `<a href>`, кнопки с `onclick`/`data-*` и `<script>`.
   */
  fun parseRoutesFromPortalHtml(html: String): List<TransitRoute> {
    if (html.isBlank() || isErrorStub(html)) return emptyList()

    val doc = Jsoup.parse(html)
    val candidates = mutableListOf<Pair<String, String>>()

    // 1. Все выпадающие списки (<select><option>)
    for (option in doc.select("select option")) {
      val id =
        option.attr("value").trim()
          .ifBlank { option.attr("data-marsh").trim() }
          .ifBlank { option.attr("data-id").trim() }
      val label = option.text().trim()
      if (id.isNotBlank() && label.isNotBlank()) {
        candidates += id to label
      }
    }

    // 2. Все ссылки (<a href>) с параметрами marshlist / marsh_list / MarshSelect / marsh
    val paramIdRegex =
      Regex("""(?:marshlist|marsh_list|MarshSelect|marsh_id|marsh|route)=([A-Za-zА-Яа-я0-9_-]+)""", RegexOption.IGNORE_CASE)
    for (link in doc.select("a[href]")) {
      val href = link.attr("href").trim()
      val onclick = link.attr("onclick").trim()
      val combinedAttr = "$href $onclick"
      val id =
        paramIdRegex.find(combinedAttr)?.groupValues?.getOrNull(1)
          ?: extractNumberArgFromCall(onclick)
          ?: link.attr("data-marsh").trim().takeIf { it.isNotEmpty() }
          ?: link.attr("data-id").trim().takeIf { it.isNotEmpty() }
      val label = link.text().trim().ifBlank { link.attr("title").trim() }
      if (!id.isNullOrBlank() && label.isNotBlank()) {
        candidates += id to label
      }
    }

    // 3. Кнопки, input, элементы списка и блоки с onclick / data-*
    for (el in doc.select("button, input[type=button], input[type=submit], li[onclick], div[onclick], span[onclick], [data-marsh], [data-marshlist], [data-marsh_list]")) {
      val onclick = el.attr("onclick").trim()
      val id =
        el.attr("data-marshlist").trim().takeIf { it.isNotEmpty() }
          ?: el.attr("data-marsh_list").trim().takeIf { it.isNotEmpty() }
          ?: el.attr("data-marsh").trim().takeIf { it.isNotEmpty() }
          ?: paramIdRegex.find(onclick)?.groupValues?.getOrNull(1)
          ?: extractNumberArgFromCall(onclick)
          ?: el.attr("value").trim().takeIf { it.all(Char::isDigit) && it.length >= 3 }
      val label = el.text().trim().ifBlank { el.attr("value").trim() }.ifBlank { el.attr("title").trim() }
      if (!id.isNullOrBlank() && label.isNotBlank()) {
        candidates += id to label
      }
    }

    // 4. JS-вставки вида {id: "1021", name: "Авт 21"} или marshlist=1021
    val scripts = doc.select("script").joinToString("\n") { it.data() }
    if (scripts.isNotBlank()) {
      val jsPairRegex =
        Regex("""(?:marshlist|marsh_list|MarshSelect)\s*=\s*['"]?(\d{3,5})['"]?[^;\n]{0,80}?(?:Авт|Трол|Т\d|\d+)""", RegexOption.IGNORE_CASE)
      jsPairRegex.findAll(scripts).forEach { m ->
        val id = m.groupValues[1]
        candidates += id to m.value
      }
      val jsObjRegex =
        Regex("""\{\s*[^}]*?(?:id|marsh|marsh_list|marshlist)\s*[:=]\s*['"]?(\d{3,5})['"]?\s*,\s*[^}]*?(?:name|title|label|num)\s*[:=]\s*['"]([^'"]{1,40})['"]""", RegexOption.IGNORE_CASE)
      jsObjRegex.findAll(scripts).forEach { m ->
        candidates += m.groupValues[1] to m.groupValues[2]
      }
    }

    val routes = mutableListOf<TransitRoute>()
    val seenKeys = HashSet<String>()

    for ((rawId, rawLabel) in candidates) {
      val internalId = rawId.trim()
      val label = rawLabel.trim()
      if (internalId.isBlank() || internalId == "0" || internalId == "-1") continue
      if (label.isBlank() || label.contains("выберите", ignoreCase = true)) continue

      val isTrolley =
        label.contains("трол", ignoreCase = true) ||
          (label.startsWith("Т") && label.drop(1).trim().firstOrNull()?.isDigit() == true) ||
          (internalId.length == 4 && internalId.startsWith("2"))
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

  /** Находит ссылки на подстраницы маршрутов/расписания с главной `m.cdsvyatka.com`. */
  fun extractPortalRouteSubpages(html: String): List<String> {
    if (html.isBlank()) return emptyList()
    val doc = Jsoup.parse(html)
    val urls = LinkedHashSet<String>()
    for (el in doc.select("a[href]")) {
      val href = el.attr("href").trim()
      if (href.contains(".php", ignoreCase = true) &&
        (href.contains("marsh", ignoreCase = true) ||
          href.contains("rasp", ignoreCase = true) ||
          href.contains("map", ignoreCase = true) ||
          href.contains("bus", ignoreCase = true) ||
          href.contains("trol", ignoreCase = true))
      ) {
        val clean = href.substringBefore("#")
        if (clean.isNotBlank() && !clean.startsWith("javascript:", ignoreCase = true)) {
          urls += clean
        }
      }
    }
    return urls.take(4)
  }

  private fun extractNumberArgFromCall(onclick: String): String? {
    if (onclick.isBlank()) return null
    return Regex("""\(\s*['"]?(\d{3,5})['"]?\s*[,)]""").find(onclick)?.groupValues?.getOrNull(1)
  }

  /**
   * Парсинг `https://m.cdsvyatka.com/marsh_stops.php?marshlist=<ID>` через Jsoup.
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
   * Разбирает ответ `mobile_map.php` (HTML/JS или JSON):
   * вытаскивает координаты бортов, а также вызовы `fetch`/`$.ajax`/`$.post`/`$.get`
   * с очищенным именем `.php` и списком параметров (без пустых `marsh_list=`).
   */
  fun parseMobileMapResponse(
    rawPayload: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): MobileMapParseResult {
    val trimmed = rawPayload.trim()
    if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) {
      return MobileMapParseResult(isEmptyLineConfirmed = true)
    }
    if (isErrorStub(trimmed)) {
      return MobileMapParseResult(isErrorStub = true)
    }

    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
      val vehicles = parseVehiclesPayload(trimmed, routeId, routeNumber, transportType)
      return MobileMapParseResult(
        vehicles = vehicles,
        isEmptyLineConfirmed = vehicles.isEmpty(),
      )
    }

    val doc = Jsoup.parse(trimmed)
    val scriptsText = doc.select("script").joinToString("\n") { it.data() }
    val searchCorpus = if (scriptsText.isNotBlank()) scriptsText else trimmed

    val ajaxEndpoints = extractAjaxEndpoints(searchCorpus)

    val embeddedVehicles =
      parseVehiclesPayload(searchCorpus, routeId, routeNumber, transportType)
    if (embeddedVehicles.isNotEmpty()) {
      return MobileMapParseResult(
        vehicles = embeddedVehicles,
        discoveredAjaxEndpoints = ajaxEndpoints,
      )
    }

    val hasMapContainer =
      doc.select("#map, #YMapsID, .ymaps-map, .leaflet-container").isNotEmpty() ||
        searchCorpus.contains("marsh", ignoreCase = true) ||
        ajaxEndpoints.isNotEmpty()

    return MobileMapParseResult(
      vehicles = emptyList(),
      discoveredAjaxEndpoints = ajaxEndpoints,
      isEmptyLineConfirmed = hasMapContainer && ajaxEndpoints.isEmpty(),
    )
  }

  /**
   * Универсальный разбор ответа `prepare_marker_buss.php` и других эндпоинтов координат бортов:
   * - JSON-массив объектов / объект с полем `buses`/`vehicles`/`data`/etc.
   * - JSON-массив массивов (`[[58.601, 49.665, "А405КВ43", ...]]`)
   * - Строки с разделителями (`;`, `|`, `\t`)
   * - JS-маркеры (`L.marker`, `Placemark`, `LatLng`, `addBus`)
   */
  fun parseVehiclesPayload(
    rawPayload: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): List<VehicleUnit> {
    val trimmed = rawPayload.trim()
    if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true) || isErrorStub(trimmed)) {
      return emptyList()
    }

    // 1. Чистый JSON
    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
      val fromJson = parseVehiclesJson(trimmed, routeId, routeNumber, transportType)
      if (fromJson.isNotEmpty()) return fromJson
    }

    // 2. Встроенные JSON массивы в JS
    val embeddedFromJson =
      extractEmbeddedJsonArrays(trimmed).flatMap { json ->
        parseVehiclesJson(json, routeId, routeNumber, transportType)
      }
    if (embeddedFromJson.isNotEmpty()) return embeddedFromJson

    // 3. Строковый формат с разделителями (;|) — частый паттерн PHP-скриптов ЦДС
    val delimitedVehicles =
      parseDelimitedVehicles(trimmed, routeId, routeNumber, transportType)
    if (delimitedVehicles.isNotEmpty()) return delimitedVehicles

    // 4. JS-маркеры карт
    return parseJsMarkers(trimmed, routeId, routeNumber, transportType)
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
            ?: parsedRoot["markers"]
            ?: parsedRoot["anims"]
            ?: parsedRoot["data"]
            ?: parsedRoot["items"]
            ?: parsedRoot["cars"]
            ?: parsedRoot["features"]
            ?: parsedRoot["rows"]) as? List<*> ?: emptyList<Any>()
        }
        else -> emptyList<Any>()
      }

    val result = mutableListOf<VehicleUnit>()
    rawList.forEachIndexed { index, element ->
      when (element) {
        is Map<*, *> -> {
          parseVehicleMapItem(element, index, routeId, routeNumber, transportType)?.let {
            result += it
          }
        }
        is List<*> -> {
          parseVehicleArrayItem(element, index, routeId, routeNumber, transportType)?.let {
            result += it
          }
        }
      }
    }
    return result
  }

  private fun parseVehicleMapItem(
    item: Map<*, *>,
    index: Int,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): VehicleUnit? {
    val geometry = item["geometry"] as? Map<*, *>
    val coords = geometry?.get("coordinates") as? List<*>
    val properties = item["properties"] as? Map<*, *> ?: item

    val rawLat =
      item.optDoubleAny("lat", "Lat", "latitude", "y", "coord_y", "shirota", "lat_wgs")
        ?: properties.optDoubleAny("lat", "Lat", "latitude", "y", "coord_y")
        ?: (coords?.getOrNull(1) as? Number)?.toDouble()
        ?: (coords?.getOrNull(0) as? Number)?.toDouble()?.takeIf { normalizeCoord(it) in 55.0..62.0 }
    val rawLon =
      item.optDoubleAny("lon", "Lon", "lng", "longitude", "x", "coord_x", "dolgota", "lon_wgs")
        ?: properties.optDoubleAny("lon", "Lon", "lng", "longitude", "x", "coord_x")
        ?: (coords?.getOrNull(0) as? Number)?.toDouble()?.takeIf { normalizeCoord(it) in 45.0..55.0 }
        ?: (coords?.getOrNull(1) as? Number)?.toDouble()?.takeIf { normalizeCoord(it) in 45.0..55.0 }

    val lat = rawLat?.let(::normalizeCoord)
    val lon = rawLon?.let(::normalizeCoord)
    if (lat == null || lon == null || lat !in 55.0..62.0 || lon !in 45.0..55.0) {
      return null
    }

    val gosNum =
      properties.optStringAny(
        "gosnum", "gos_num", "gosNomer", "plate", "bort", "board",
        "num", "name", "title", "hint", "hintContent", "balloonContent", "text",
      )
    val garageNum =
      properties.optStringAny("garag", "garage", "gar_num", "garNum", "tabnum", "id")
    val displayBoard =
      when {
        gosNum != null && garageNum != null && !gosNum.contains(garageNum) -> "$gosNum (гар. №$garageNum)"
        gosNum != null -> gosNum
        garageNum != null -> "Борт №$garageNum"
        else -> "Борт №${index + 1}"
      }

    val speed =
      properties.optDoubleAny("speed", "Speed", "spd")
        ?: item.optDoubleAny("speed", "Speed", "spd")
        ?: 0.0
    val heading =
      properties.optDoubleAny("azimuth", "azimut", "course", "dir", "direction", "heading", "angle")
        ?: item.optDoubleAny("azimuth", "azimut", "course", "dir", "direction", "heading", "angle")
        ?: 0.0
    val id = properties.optStringAny("id", "uid", "ts_id", "garag") ?: "$routeId-$displayBoard"

    return VehicleUnit(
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
    )
  }

  private fun parseVehicleArrayItem(
    arr: List<*>,
    index: Int,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): VehicleUnit? {
    val nums =
      arr.mapIndexedNotNull { idx, v ->
        val d =
          when (v) {
            is Number -> v.toDouble()
            is String -> v.replace(',', '.').toDoubleOrNull()
            else -> null
          }?.let(::normalizeCoord)
        if (d != null) idx to d else null
      }
    val latPair = nums.firstOrNull { it.second in 55.0..62.0 } ?: return null
    val lonPair = nums.firstOrNull { it.first != latPair.first && it.second in 45.0..55.0 } ?: return null

    val textTokens =
      arr.mapNotNull { it as? String }
        .map { it.trim() }
        .filter { it.isNotEmpty() && it.replace(',', '.').toDoubleOrNull() == null }
    val board = textTokens.firstOrNull() ?: "Борт №${index + 1}"
    val heading =
      nums.firstOrNull {
        it.first != latPair.first && it.first != lonPair.first && it.second in 0.0..360.0
      }?.second ?: 0.0
    val speed = extractSpeedFromTokens(textTokens) ?: 0.0

    return VehicleUnit(
      id = "${routeId}_arr_$index",
      boardNumber = board,
      routeId = routeId,
      routeNumber = routeNumber,
      transportType = transportType,
      latitude = latPair.second,
      longitude = lonPair.second,
      speedKmh = speed,
      headingDeg = heading,
      updatedAtMillis = System.currentTimeMillis(),
    )
  }

  private fun parseDelimitedVehicles(
    raw: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): List<VehicleUnit> {
    if (raw.contains("<html", ignoreCase = true) || raw.contains("<!doctype", ignoreCase = true)) {
      return emptyList()
    }
    val result = mutableListOf<VehicleUnit>()
    val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
    lines.forEachIndexed { idx, line ->
      val parts = line.split(';', '|', '\t').map { it.trim() }
      if (parts.size < 2) return@forEachIndexed
      val coords =
        parts.mapNotNull { token ->
          token.replace(',', '.').toDoubleOrNull()?.let(::normalizeCoord)
        }
      val lat = coords.firstOrNull { it in 55.0..62.0 } ?: return@forEachIndexed
      val lon = coords.firstOrNull { it in 45.0..55.0 } ?: return@forEachIndexed
      val label =
        parts.firstOrNull { it.isNotBlank() && it.replace(',', '.').toDoubleOrNull() == null }
          ?: "Борт №${idx + 1}"
      val azimuth =
        coords.firstOrNull { it != lat && it != lon && it in 0.0..360.0 } ?: 0.0
      val speed =
        extractSpeedFromTokens(parts) ?: 0.0
      result +=
        VehicleUnit(
          id = "${routeId}_txt_$idx",
          boardNumber = label,
          routeId = routeId,
          routeNumber = routeNumber,
          transportType = transportType,
          latitude = lat,
          longitude = lon,
          speedKmh = speed,
          headingDeg = azimuth,
          updatedAtMillis = System.currentTimeMillis(),
        )
    }
    return result
  }

  /**
   * Парсит ответ `prepare_scheme_track.php` (JSON / GeoJSON / JS-маркеры / разделители)
   * в упорядоченный список остановок с координатами Кирова.
   */
  fun parseSchemeTrackStops(rawPayload: String): List<BusStop> {
    val trimmed = rawPayload.trim()
    if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true) || isErrorStub(trimmed)) {
      return emptyList()
    }

    val stops = mutableListOf<BusStop>()
    val seenNames = HashSet<String>()

    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
      val root = runCatching { moshi.adapter(Any::class.java).fromJson(trimmed) }.getOrNull()
      val items: List<*> =
        when (root) {
          is List<*> -> root
          is Map<*, *> ->
            (root["stops"] ?: root["stations"] ?: root["features"] ?: root["data"] ?: root["points"]) as? List<*>
              ?: emptyList<Any>()
          else -> emptyList<Any>()
        }

      items.forEachIndexed { idx, rawItem ->
        val map = rawItem as? Map<*, *> ?: return@forEachIndexed
        val geom = map["geometry"] as? Map<*, *>
        val coords = geom?.get("coordinates") as? List<*>
        val props = map["properties"] as? Map<*, *> ?: map

        val lat =
          (map.optDoubleAny("lat", "Lat", "latitude", "y", "coord_y")
            ?: props.optDoubleAny("lat", "Lat", "latitude", "y")
            ?: (coords?.getOrNull(1) as? Number)?.toDouble())
            ?.let(::normalizeCoord)
        val lon =
          (map.optDoubleAny("lon", "Lon", "lng", "longitude", "x", "coord_x")
            ?: props.optDoubleAny("lon", "Lon", "lng", "longitude", "x")
            ?: (coords?.getOrNull(0) as? Number)?.toDouble())
            ?.let(::normalizeCoord)
        val name =
          props.optStringAny("name", "stop_name", "stopName", "title", "label", "hintContent")
        if (lat != null && lon != null && lat in 55.0..62.0 && lon in 45.0..55.0 && !name.isNullOrBlank()) {
          if (seenNames.add(name.lowercase())) {
            stops +=
              BusStop(
                id = "cds_scheme_$idx",
                name = name,
                latitude = lat,
                longitude = lon,
                orderIndex = stops.size,
              )
          }
        }
      }
      if (stops.size >= 2) return stops
    }

    // JS / текстовые маркеры остановок вида marker([58.597, 49.663], {title: "ЦУМ"})
    val markerRegex =
      Regex("""(58\.\d+)\s*[,;]\s*(49\.\d+)[^\n;]{0,140}?['"]([А-ЯЁA-Z][^'"]{2,60})['"]""")
    markerRegex.findAll(trimmed).forEachIndexed { idx, m ->
      val lat = m.groupValues[1].toDoubleOrNull() ?: return@forEachIndexed
      val lon = m.groupValues[2].toDoubleOrNull() ?: return@forEachIndexed
      val name = m.groupValues[3].trim()
      if (seenNames.add(name.lowercase())) {
        stops +=
          BusStop(
            id = "cds_scheme_js_$idx",
            name = name,
            latitude = lat,
            longitude = lon,
            orderIndex = stops.size,
          )
      }
    }
    return stops
  }

  /**
   * Извлекает из JS кода `mobile_map.php` вызовы `fetch`, `$.ajax`, `$.post`, `$.get`,
   * очищает `?marsh_list=` от пустого значения и сохраняет точные имена параметров.
   */
  fun extractAjaxEndpoints(script: String): List<DiscoveredAjaxEndpoint> {
    val byPath = LinkedHashMap<String, DiscoveredAjaxEndpoint>()

    fun record(rawUrl: String, methodHint: String, extraBody: String = "") {
      val cleanPath = rawUrl.substringBefore("?").trim().trimStart('/')
      if (cleanPath.isBlank() || !cleanPath.endsWith(".php", ignoreCase = true)) return
      if (cleanPath.equals("mobile_map.php", ignoreCase = true) ||
        cleanPath.equals("marsh_stops.php", ignoreCase = true) ||
        cleanPath.equals("rasp.php", ignoreCase = true) ||
        cleanPath.equals("prediction.php", ignoreCase = true)
      ) {
        return
      }
      val queryPart = rawUrl.substringAfter("?", "")
      val params = LinkedHashSet<String>()
      Regex("""([A-Za-z0-9_]+)=""").findAll(queryPart).forEach { m ->
        params += m.groupValues[1]
      }
      Regex("""([A-Za-z0-9_]*marsh[A-Za-z0-9_]*)\s*:""", RegexOption.IGNORE_CASE)
        .findAll(extraBody)
        .forEach { m -> params += m.groupValues[1] }
      if (params.isEmpty()) {
        params += "marsh_list"
        params += "marshlist"
      }
      byPath.putIfAbsent(
        cleanPath,
        DiscoveredAjaxEndpoint(
          cleanPath = cleanPath,
          method = methodHint,
          paramNames = params.toList(),
        ),
      )
    }

    // $.post("url.php...", {marsh_list: ...}) / $.get(...)
    Regex("""\$\.(post|get)\(\s*['"]([^'"]+\.php[^'"]*)['"]([^)]{0,240})""", RegexOption.IGNORE_CASE)
      .findAll(script)
      .forEach { m ->
        record(m.groupValues[2], m.groupValues[1].uppercase(), m.groupValues[3])
      }

    // $.ajax({ url: "...", type/method: "POST", data: {...} })
    Regex("""\$\.ajax\s*\(\s*\{(.*?)\}\s*\)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
      .findAll(script)
      .forEach { m ->
        val block = m.groupValues[1]
        val url = Regex("""url\s*:\s*['"]([^'"]+\.php[^'"]*)['"]""").find(block)?.groupValues?.getOrNull(1)
          ?: return@forEach
        val method =
          Regex("""(?:type|method)\s*:\s*['"](GET|POST)['"]""", RegexOption.IGNORE_CASE)
            .find(block)?.groupValues?.getOrNull(1)?.uppercase() ?: "POST"
        record(url, method, block)
      }

    // fetch("url.php...", { method: ... })
    Regex("""fetch\s*\(\s*['"]([^'"]+\.php[^'"]*)['"]([^)]{0,240})""", RegexOption.IGNORE_CASE)
      .findAll(script)
      .forEach { m ->
        val opts = m.groupValues[2]
        val method =
          if (opts.contains("POST", ignoreCase = true)) "POST" else "GET"
        record(m.groupValues[1], method, opts)
      }

    // Любые другие строковые упоминания prepare_*.php или marker/buss скриптов
    Regex("""['"]([a-zA-Z0-9_./-]*(?:prepare_|marker|buss|vehicle|bus|car)[a-zA-Z0-9_./-]*\.php(?:\?[^'"]*)?)['"]""", RegexOption.IGNORE_CASE)
      .findAll(script)
      .forEach { m ->
        record(m.groupValues[1], "POST")
      }

    return byPath.values.toList()
  }

  private fun extractEmbeddedJsonArrays(script: String): List<String> {
    val list = mutableListOf<String>()
    val namedPattern =
      Regex("""(?:buses|vehicles|anims|cars|markers)\s*[:=]\s*(\[\s*[\{\[].*?[\}\]]\s*\])""", RegexOption.DOT_MATCHES_ALL)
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
      val speed =
        Regex("""(?:speed|spd)\s*[:=]\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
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
          speedKmh = speed,
          headingDeg = azimuth,
          updatedAtMillis = System.currentTimeMillis(),
        )
    }
    return result
  }

  private fun extractRouteNumber(label: String, type: TransportType): String? {
    val trimmed = label.trim()
    val numRegex = Regex("""(?:Авт\.?|Тролл\.?|Троллейбус|Автобус)?\s*([КкKkТтTt]?\d+[А-Яа-яA-Za-z]?)""", RegexOption.IGNORE_CASE)
    val rawToken = numRegex.find(trimmed)?.groupValues?.getOrNull(1)?.uppercase() ?: return null
    val cyrillicToken = rawToken.replace('T', 'Т').replace('K', 'К')
    return if (type == TransportType.TROLLEYBUS && cyrillicToken.firstOrNull()?.isDigit() == true) {
      "Т$cyrillicToken"
    } else {
      cyrillicToken
    }
  }

  private fun normalizeCoord(raw: Double): Double =
    if (raw > 1000.0) raw / 1_000_000.0 else raw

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
