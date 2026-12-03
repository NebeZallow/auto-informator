package com.example.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
  entities = [DspPresetEntity::class],
  version = 1,
  exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
  abstract fun dspPresetDao(): DspPresetDao
}
