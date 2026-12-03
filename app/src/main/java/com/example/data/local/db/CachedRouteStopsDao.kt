package com.example.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface CachedRouteStopsDao {
  @Query("SELECT * FROM cached_route_stops WHERE routeId = :routeId LIMIT 1")
  suspend fun getRouteStops(routeId: String): CachedRouteStopsEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun saveRouteStops(entity: CachedRouteStopsEntity)

  @Query("DELETE FROM cached_route_stops")
  suspend fun clearAll()
}
