package com.example.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DspPresetDao {
  @Query("SELECT * FROM dsp_presets ORDER BY createdAtMillis DESC")
  fun observeAllPresets(): Flow<List<DspPresetEntity>>

  @Query("SELECT * FROM dsp_presets ORDER BY createdAtMillis DESC")
  suspend fun getAllPresetsOnce(): List<DspPresetEntity>

  @Query("SELECT COUNT(*) FROM dsp_presets")
  suspend fun countPresets(): Int

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertPreset(preset: DspPresetEntity): Long

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertPresets(presets: List<DspPresetEntity>)

  @Query("DELETE FROM dsp_presets WHERE id = :id")
  suspend fun deletePresetById(id: Long)
}
