package com.example.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
  entities = [DspPresetEntity::class, CachedRouteStopsEntity::class],
  version = 2,
  exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
  abstract fun dspPresetDao(): DspPresetDao
  abstract fun cachedRouteStopsDao(): CachedRouteStopsDao

  companion object {
    val MIGRATION_1_2 = object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `cached_route_stops` (
            `routeId` TEXT NOT NULL,
            `routeNumber` TEXT NOT NULL,
            `transportType` TEXT NOT NULL,
            `forwardStopsJson` TEXT NOT NULL,
            `reverseStopsJson` TEXT NOT NULL,
            `sourceLabel` TEXT NOT NULL,
            `cachedAtMillis` INTEGER NOT NULL,
            PRIMARY KEY(`routeId`)
          )
          """.trimIndent()
        )
      }
    }
  }
}
