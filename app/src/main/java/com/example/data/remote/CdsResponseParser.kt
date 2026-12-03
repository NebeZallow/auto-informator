package com.example.data.remote

import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import com.squareup.moshi.Moshi
import javax.inject.Inject

/**
 * Устойчивый парсер ответов ЦДС Вятка / Транснавигация (JSON-массивы, объекты и geo-поля)
 * на базе Moshi (работает одинаково в Android-рантайме и в чистых JVM unit-тестах).
 */
class CdsResponseParser @Inject constructor(
  private val moshi: Moshi,
) {

  fun parseVehicles(
    rawPayload: String,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
  ): List<VehicleUnit> {
    val trimmed = rawPayload.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("<")) {
      return emptyList()
    }

    val parsedRoot =
      runCatching { moshi.adapter(Any::class.java).fromJson(trimmed) }.getOrNull()
        ?: return emptyList()

    val rawList: List<*> =
      when (parsedRoot) {
        is List<*> -> parsedRoot
        is Map<*, *> -> {
          (parsedRoot["buses"]
            ?: parsedRoot["vehicles"]
            ?: parsedRoot["anims"]
            ?: parsedRoot["data"]
            ?: parsedRoot["items"]) as? List<*> ?: emptyList<Any>()
        }
        else -> emptyList<Any>()
      }

    val result = mutableListOf<VehicleUnit>()
    rawList.forEachIndexed { index, element ->
      val item = element as? Map<*, *> ?: return@forEachIndexed
      val lat = item.optDoubleAny("lat", "Lat", "latitude", "y", "coord_y")
      val lon = item.optDoubleAny("lon", "Lon", "lng", "longitude", "x", "coord_x")
      if (lat == null || lon == null || lat !in 55.0..62.0 || lon !in 45.0..55.0) {
        return@forEachIndexed
      }

      val board =
        item.optStringAny("gosnum", "bort", "board", "number", "name", "id")
          ?: "КРВ-${index + 1}"
      val speed = item.optDoubleAny("speed", "Speed", "spd") ?: 0.0
      val heading = item.optDoubleAny("course", "azimuth", "dir", "heading") ?: 0.0
      val id = item.optStringAny("id", "uid", "ts_id") ?: "$routeId-$board"

      result +=
        VehicleUnit(
          id = id,
          boardNumber = board,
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
