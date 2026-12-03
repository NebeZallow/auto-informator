package com.example.data.local.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.domain.model.BusStop
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types

@JsonClass(generateAdapter = true)
data class CachedStopDto(
  val id: String,
  val name: String,
  val latitude: Double,
  val longitude: Double,
  val orderIndex: Int,
)

@Entity(tableName = "cached_route_stops")
data class CachedRouteStopsEntity(
  @PrimaryKey val routeId: String,
  val routeNumber: String,
  val transportType: String,
  val forwardStopsJson: String,
  val reverseStopsJson: String,
  val sourceLabel: String,
  val cachedAtMillis: Long = System.currentTimeMillis(),
) {
  companion object {
    fun encodeStops(moshi: Moshi, stops: List<BusStop>): String {
      val type = Types.newParameterizedType(List::class.java, CachedStopDto::class.java)
      val adapter = moshi.adapter<List<CachedStopDto>>(type)
      return adapter.toJson(
        stops.map { CachedStopDto(it.id, it.name, it.latitude, it.longitude, it.orderIndex) }
      )
    }

    fun decodeStops(moshi: Moshi, json: String): List<BusStop> {
      val type = Types.newParameterizedType(List::class.java, CachedStopDto::class.java)
      val adapter = moshi.adapter<List<CachedStopDto>>(type)
      val list = runCatching { adapter.fromJson(json) }.getOrNull().orEmpty()
      return list.mapIndexed { idx, dto ->
        BusStop(dto.id, dto.name, dto.latitude, dto.longitude, idx)
      }
    }
  }
}
