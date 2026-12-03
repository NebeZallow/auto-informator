package com.example

import com.example.data.local.backup.PresetJsonSerializer
import com.example.data.local.db.DspPresetDao
import com.example.data.local.db.DspPresetEntity
import com.example.data.logging.AppLogger
import com.example.data.presets.PresetRepositoryImpl
import com.example.domain.model.DspOutputMode
import com.example.domain.model.DspSettings
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetRepositoryAndBackupTest {

  private class FakeDspPresetDao : DspPresetDao {
    private val items = MutableStateFlow<List<DspPresetEntity>>(emptyList())
    private var nextId = 1L

    override fun observeAllPresets(): Flow<List<DspPresetEntity>> = items

    override suspend fun getAllPresetsOnce(): List<DspPresetEntity> = items.value

    override suspend fun countPresets(): Int = items.value.size

    override suspend fun insertPreset(preset: DspPresetEntity): Long {
      val id = if (preset.id == 0L) nextId++ else preset.id
      val saved = preset.copy(id = id)
      items.value = items.value.filterNot { it.id == id } + saved
      return id
    }

    override suspend fun insertPresets(presets: List<DspPresetEntity>) {
      presets.forEach { insertPreset(it) }
    }

    override suspend fun deletePresetById(id: Long) {
      items.value = items.value.filterNot { it.id == id }
    }
  }

  @Test
  fun `presets save, export to JSON, and import roundtrip works cleanly`() = runTest {
    val dao = FakeDspPresetDao()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val serializer = PresetJsonSerializer(moshi)
    val repo = PresetRepositoryImpl(dao, serializer, AppLogger())

    repo.savePreset(
      "Ночной сабвуфер",
      DspSettings(
        outputMode = DspOutputMode.BASS_ONLY,
        subBassBoostDb = 20f,
        lowPassCutoffHz = 86f,
        overdriveIntensity = 0.65f,
      ),
    )

    val json = repo.exportPresetsToJson()
    assertTrue(json.contains("Ночной сабвуфер"))

    dao.deletePresetById(1L)
    assertEquals(0, repo.observePresets().first().size)

    val importedCount = repo.importPresetsFromJson(json)
    assertEquals(1, importedCount)
    val restored = repo.observePresets().first().first()
    assertEquals("Ночной сабвуфер", restored.name)
    assertEquals(86f, restored.lowPassCutoffHz, 0.01f)
  }
}
