package com.example.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.DspOutputMode
import com.example.domain.model.DspSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dspDataStore: DataStore<Preferences> by preferencesDataStore(name = "kirov_dsp_prefs")

@Singleton
class DspPreferencesDataSource @Inject constructor(
  @ApplicationContext private val context: Context,
) {
  private object Keys {
    val OUTPUT_MODE = stringPreferencesKey("output_mode")
    val SUB_BASS_BOOST_DB = floatPreferencesKey("sub_bass_boost_db")
    val LPF_CUTOFF_HZ = floatPreferencesKey("lpf_cutoff_hz")
    val OVERDRIVE = floatPreferencesKey("overdrive_intensity")
    val KEEP_ALIVE_15HZ = booleanPreferencesKey("keep_alive_15hz")
    val KEEP_ALIVE_AMP = floatPreferencesKey("keep_alive_amp")
    val TTS_PITCH = floatPreferencesKey("tts_pitch")
    val TTS_RATE = floatPreferencesKey("tts_rate")
    val ARRIVAL_RADIUS = floatPreferencesKey("arrival_radius")
    val DEPARTURE_RADIUS = floatPreferencesKey("departure_radius")
    val AUDIO_FOLDER_URI = stringPreferencesKey("custom_audio_folder_uri")
  }

  val settingsFlow: Flow<DspSettings> =
    context.dspDataStore.data.map { prefs ->
      val modeName = prefs[Keys.OUTPUT_MODE] ?: DspOutputMode.FULL_RANGE.name
      val mode = runCatching { DspOutputMode.valueOf(modeName) }.getOrDefault(DspOutputMode.FULL_RANGE)
      DspSettings(
        outputMode = mode,
        subBassBoostDb = prefs[Keys.SUB_BASS_BOOST_DB] ?: 14.0f,
        lowPassCutoffHz = prefs[Keys.LPF_CUTOFF_HZ] ?: 90.0f,
        overdriveIntensity = prefs[Keys.OVERDRIVE] ?: 0.35f,
        keepAlive15HzEnabled = prefs[Keys.KEEP_ALIVE_15HZ] ?: true,
        keepAliveAmplitude = prefs[Keys.KEEP_ALIVE_AMP] ?: 0.008f,
        ttsPitch = prefs[Keys.TTS_PITCH] ?: 0.72f,
        ttsRate = prefs[Keys.TTS_RATE] ?: 0.92f,
        arrivalRadiusMeters = prefs[Keys.ARRIVAL_RADIUS] ?: 38.0f,
        departureRadiusMeters = prefs[Keys.DEPARTURE_RADIUS] ?: 50.0f,
        customAudioFolderUri = prefs[Keys.AUDIO_FOLDER_URI],
      )
    }

  suspend fun saveSettings(settings: DspSettings) {
    context.dspDataStore.edit { prefs ->
      prefs[Keys.OUTPUT_MODE] = settings.outputMode.name
      prefs[Keys.SUB_BASS_BOOST_DB] = settings.subBassBoostDb
      prefs[Keys.LPF_CUTOFF_HZ] = settings.lowPassCutoffHz
      prefs[Keys.OVERDRIVE] = settings.overdriveIntensity
      prefs[Keys.KEEP_ALIVE_15HZ] = settings.keepAlive15HzEnabled
      prefs[Keys.KEEP_ALIVE_AMP] = settings.keepAliveAmplitude
      prefs[Keys.TTS_PITCH] = settings.ttsPitch
      prefs[Keys.TTS_RATE] = settings.ttsRate
      prefs[Keys.ARRIVAL_RADIUS] = settings.arrivalRadiusMeters
      prefs[Keys.DEPARTURE_RADIUS] = settings.departureRadiusMeters
      if (settings.customAudioFolderUri != null) {
        prefs[Keys.AUDIO_FOLDER_URI] = settings.customAudioFolderUri
      } else {
        prefs.remove(Keys.AUDIO_FOLDER_URI)
      }
    }
  }
}
