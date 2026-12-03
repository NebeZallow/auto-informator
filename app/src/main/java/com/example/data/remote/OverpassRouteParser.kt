package com.example.data.remote

import com.example.domain.model.BusStop
import com.example.domain.model.TransportType
import com.squareup.moshi.Moshi
import javax.inject.Inject
import javax.inject.Singleton

data class OverpassRouteScheme(
  val forwardStops: List<BusStop>,
  val reverseStops: List<BusStop>,
  val stopCoordinatesByName: Map<String, Pair<Double, Double>>,
)

/**
 * Генератор Overpass QL запросов для границ г. Кирова (`58.50,49.50,58.70,49.80`)
 * и парсер координат остановок маршрута и всех остановочных пунктов города.
 */
@Singleton
class OverpassRouteParser @Inject constructor(
  private val moshi: Moshi,
) {
  fun buildRouteQuery(routeNumber: String, transportType: TransportType): String {
    val bbox = CdsApiConfig.KIROV_BBOX
    val osmRouteTag = if (transportType == TransportType.TROLLEYBUS) "trolleybus" else "bus"
    val cleanNum = routeNumber.trim().uppercase()
    val refPattern =
      when {
        cleanNum.startsWith("Т") -> {
          val digits = cleanNum.removePrefix("Т")
          "^(${cleanNum}|T${digits}|${digits})$"
        }
        cleanNum.startsWith("К") -> {
          val digits = cleanNum.removePrefix("К")
          "^(${cleanNum}|K${digits}|${digits})$"
        }
        else -> "^${Regex.escape(cleanNum)}$"
      }

    return """
      [out:json][timeout:10];
      (
        relation["type"="route"]["route"="$osmRouteTag"]["ref"~"$refPattern"]($bbox);
      )->.routes;
      .routes out body;
      node(r.routes:"stop|stop_entry_only|stop_exit_only|platform|platform_entry_only|platform_exit_only");
      out body qt;
      way(r.routes:"platform|platform_entry_only|platform_exit_only");
      out center qt;
    """.trimIndent()
  }

  fun buildCityBusStopsQuery(): String =
    """
      [out:json][timeout:12];
      node["highway"="bus_stop"]["name"](${CdsApiConfig.KIROV_BBOX});
      out body qt;
    """.trimIndent()

  fun parseRouteScheme(rawJson: String): OverpassRouteScheme? {
    val root =
      runCatching { moshi.adapter(Map::class.java).fromJson(rawJson) }.getOrNull()
        ?: return null
    val elements = root["elements"] as? List<*> ?: return null

    val nodesById = HashMap<Long, Map<*, *>>()
    val waysById = HashMap<Long, Map<*, *>>()
    val relations = mutableListOf<Map<*, *>>()
    val stopCoordsByNormalizedName = HashMap<String, Pair<Double, Double>>()

    for (rawEl in elements) {
      val el = rawEl as? Map<*, *> ?: continue
      val type = el["type"]?.toString()
      val id = (el["id"] as? Number)?.toLong()
      when (type) {
        "node" -> {
          if (id != null) nodesById[id] = el
          val lat = (el["lat"] as? Number)?.toDouble()
          val lon = (el["lon"] as? Number)?.toDouble()
          val tags = el["tags"] as? Map<*, *>
          val name = tags?.get("name")?.toString()?.trim()
          if (lat != null && lon != null && !name.isNullOrBlank()) {
            stopCoordsByNormalizedName.putIfAbsent(normalizeStopName(name), lat to lon)
          }
        }
        "way" -> {
          if (id != null) waysById[id] = el
          val center = el["center"] as? Map<*, *>
          val lat = (center?.get("lat") as? Number)?.toDouble()
          val lon = (center?.get("lon") as? Number)?.toDouble()
          val tags = el["tags"] as? Map<*, *>
          val name = tags?.get("name")?.toString()?.trim()
          if (lat != null && lon != null && !name.isNullOrBlank()) {
            stopCoordsByNormalizedName.putIfAbsent(normalizeStopName(name), lat to lon)
          }
        }
        "relation" -> relations += el
      }
    }

    val extractedDirs =
      relations.mapNotNull { rel ->
        val members = rel["members"] as? List<*> ?: return@mapNotNull null
        val stops = mutableListOf<BusStop>()
        var lastAddedName: String? = null

        for (rawMem in members) {
          val mem = rawMem as? Map<*, *> ?: continue
          val role = mem["role"]?.toString().orEmpty()
          if (!role.contains("stop") && !role.contains("platform")) continue

          val refId = (mem["ref"] as? Number)?.toLong() ?: continue
          val memType = mem["type"]?.toString()

          val (lat, lon, name) =
            when (memType) {
              "node" -> {
                val node = nodesById[refId] ?: continue
                val nLat = (node["lat"] as? Number)?.toDouble() ?: continue
                val nLon = (node["lon"] as? Number)?.toDouble() ?: continue
                val tags = node["tags"] as? Map<*, *>
                val nName = tags?.get("name")?.toString()?.trim()
                Triple(nLat, nLon, nName)
              }
              "way" -> {
                val way = waysById[refId] ?: continue
                val center = way["center"] as? Map<*, *> ?: continue
                val wLat = (center["lat"] as? Number)?.toDouble() ?: continue
                val wLon = (center["lon"] as? Number)?.toDouble() ?: continue
                val tags = way["tags"] as? Map<*, *>
                val wName = tags?.get("name")?.toString()?.trim()
                Triple(wLat, wLon, wName)
              }
              else -> continue
            }

          val resolvedName = name?.takeIf { it.isNotBlank() } ?: continue
          if (resolvedName.equals(lastAddedName, ignoreCase = true)) continue
          lastAddedName = resolvedName

          stops +=
            BusStop(
              id = "osm_${memType}_$refId",
              name = resolvedName,
              latitude = lat,
              longitude = lon,
              orderIndex = stops.size,
            )
        }
        stops.takeIf { it.size >= 2 }
      }

    if (extractedDirs.isEmpty() && stopCoordsByNormalizedName.isEmpty()) return null

    val forward = extractedDirs.firstOrNull().orEmpty()
    val reverse =
      if (extractedDirs.size >= 2) {
        extractedDirs[1]
      } else if (forward.isNotEmpty()) {
        forward.reversed().mapIndexed { idx, s -> s.copy(orderIndex = idx) }
      } else {
        emptyList()
      }

    return OverpassRouteScheme(
      forwardStops = forward,
      reverseStops = reverse,
      stopCoordinatesByName = stopCoordsByNormalizedName,
    )
  }

  fun matchCoordinateByName(
    stopName: String,
    coordsMap: Map<String, Pair<Double, Double>>,
  ): Pair<Double, Double>? {
    val norm = normalizeStopName(stopName)
    coordsMap[norm]?.let { return it }
    return coordsMap.entries.firstOrNull { (k, _) ->
      k.contains(norm) || norm.contains(k)
    }?.value
  }

  private fun normalizeStopName(raw: String): String =
    raw
      .lowercase()
      .replace('ё', 'е')
      .replace("остановка", "")
      .replace("ул.", "")
      .replace("улица", "")
      .replace("пл.", "")
      .replace("площадь", "")
      .replace("пр.", "")
      .replace("проспект", "")
      .replace(Regex("[^a-zа-я0-9]"), "")
}
