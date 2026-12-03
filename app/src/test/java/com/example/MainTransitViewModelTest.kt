package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioFocusController
import com.example.audio.SubBassAudioEngine
import com.example.audio.decode.PcmAudioDecoder
import com.example.audio.decode.SafAudioMatcher
import com.example.data.local.backup.PresetJsonSerializer
import com.example.data.local.db.CachedRouteStopsDao
import com.example.data.local.db.CachedRouteStopsEntity
import com.example.data.local.db.DspPresetDao
import com.example.data.local.db.DspPresetEntity
import com.example.data.local.prefs.DspPreferencesDataSource
import com.example.data.logging.AppLogger
import com.example.data.presets.PresetRepositoryImpl
import com.example.data.remote.BustimeParser
import com.example.data.remote.BustimeService
import com.example.data.remote.BustimeSocketClient
import com.example.data.remote.InMemoryCookieJar
import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassRouteParser
import com.example.data.transit.KirovRoutesCatalog
import com.example.data.transit.TransitRepositoryImpl
import com.example.domain.geofence.GeofenceEngine
import com.example.domain.model.DspOutputMode
import com.example.domain.model.TransportType
import com.example.service.TrackingServiceLauncher
import com.example.service.TransitTrackingController
import com.example.ui.viewmodel.MainTransitViewModel
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody
import okhttp3.Response as OkHttpResponse
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainTransitViewModelTest {

  private val testDispatcher = StandardTestDispatcher()

  private class FakeLauncher : TrackingServiceLauncher {
    var startCount = 0
    var stopCount = 0
    override fun startForegroundTracking() { startCount++ }
    override fun stopForegroundTracking() { stopCount++ }
  }

  private class FakeDao : DspPresetDao {
    private val flow = MutableStateFlow<List<DspPresetEntity>>(emptyList())
    private var seq = 1L
    override fun observeAllPresets(): Flow<List<DspPresetEntity>> = flow
    override suspend fun getAllPresetsOnce(): List<DspPresetEntity> = flow.value
    override suspend fun countPresets(): Int = flow.value.size
    override suspend fun insertPreset(preset: DspPresetEntity): Long {
      val id = if (preset.id == 0L) seq++ else preset.id
      flow.value = flow.value.filterNot { it.id == id } + preset.copy(id = id)
      return id
    }
    override suspend fun insertPresets(presets: List<DspPresetEntity>) {
      presets.forEach { insertPreset(it) }
    }
    override suspend fun deletePresetById(id: Long) {
      flow.value = flow.value.filterNot { it.id == id }
    }
  }

  private class FakeStopsCacheDao : CachedRouteStopsDao {
    private val map = mutableMapOf<String, CachedRouteStopsEntity>()
    override suspend fun getRouteStops(routeId: String): CachedRouteStopsEntity? = map[routeId]
    override suspend fun saveRouteStops(entity: CachedRouteStopsEntity) {
      map[entity.routeId] = entity
    }
    override suspend fun clearAll() = map.clear()
  }

  private class StubBustimeService : BustimeService {
    override suspend fun fetchPage(url: String, referer: String, accept: String): Response<ResponseBody> {
      val body =
        if (url.contains("bus-")) {
          """<html><script>var city_id=27; var bus_id=521; $.get("/ajax/bdata/");</script></html>"""
        } else {
          """<html><a href="/kirov/bus-21/">21</a></html>"""
        }
      return Response.success(body.toResponseBody("text/html".toMediaType()))
    }

    override suspend fun fetchDynamicGet(
      url: String,
      params: Map<String, String>,
      headers: Map<String, String>,
    ): Response<ResponseBody> {
      // Два борта: дальний на Филармонии и ближний прямо у ЖД вокзала (58.5833, 49.6385)
      val json =
        """
        {
          "bdata": {
            "521": [
              {"u": "far", "gosnum": "ДАЛЬНИЙ", "lat": 58.6184, "lon": 49.6582, "s": 40, "d": 180},
              {"u": "near", "gosnum": "БЛИЖНИЙ", "lat": 58.5835, "lon": 49.6386, "s": 25, "d": 45}
            ]
          }
        }
        """.trimIndent()
      return Response.success(json.toResponseBody("application/json".toMediaType()))
    }

    override suspend fun postDynamicForm(
      url: String,
      fields: Map<String, String>,
      headers: Map<String, String>,
    ): Response<ResponseBody> =
      Response.success("[]".toResponseBody("application/json".toMediaType()))

    override suspend fun postDynamicRaw(
      url: String,
      body: RequestBody,
      headers: Map<String, String>,
    ): Response<ResponseBody> =
      Response.success("{}".toResponseBody("application/json".toMediaType()))
  }

  private fun stubOverpassClient(): OverpassClient {
    val okHttp =
      OkHttpClient.Builder()
        .addInterceptor(
          Interceptor { chain ->
            OkHttpResponse.Builder()
              .request(chain.request())
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .body("{}".toResponseBody("application/json".toMediaType()))
              .build()
          }
        )
        .build()
    return OverpassClient(okHttp)
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun createViewModel(launcher: FakeLauncher): MainTransitViewModel {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val logger = AppLogger()
    val decoder = PcmAudioDecoder(context, logger)
    val safMatcher = SafAudioMatcher(context, logger)
    val focus = AudioFocusController(context, logger)
    val audioEngine = SubBassAudioEngine(context, decoder, safMatcher, focus, logger)
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val bustimeParser = BustimeParser(moshi)
    val transitRepo = TransitRepositoryImpl(
      bustimeService = StubBustimeService(),
      bustimeParser = bustimeParser,
      bustimeSocketClient = BustimeSocketClient(OkHttpClient(), bustimeParser, logger),
      cookieJar = InMemoryCookieJar(),
      overpassClient = stubOverpassClient(),
      overpassParser = OverpassRouteParser(moshi),
      cachedStopsDao = FakeStopsCacheDao(),
      moshi = moshi,
      catalog = KirovRoutesCatalog(),
      logger = logger,
    )
    val controller = TransitTrackingController(
      transitRepository = transitRepo,
      geofenceEngine = GeofenceEngine(),
      audioEngine = audioEngine,
      preferencesDataSource = DspPreferencesDataSource(context),
      logger = logger,
    )
    val presetRepo = PresetRepositoryImpl(FakeDao(), PresetJsonSerializer(moshi), logger)
    return MainTransitViewModel(
      controller = controller,
      presetRepository = presetRepo,
      audioEngine = audioEngine,
      safAudioMatcher = safMatcher,
      serviceLauncher = launcher,
      logger = logger,
    )
  }

  @Test
  fun `viewModel switches transport type, auto-selects nearest vehicle, and toggles DSP mode`() = runTest {
    val launcher = FakeLauncher()
    val vm = createViewModel(launcher)
    val collectorJob = launch(UnconfinedTestDispatcher(testScheduler)) {
      vm.uiState.collect {}
    }

    advanceUntilIdle()
    assertEquals(TransportType.BUS, vm.uiState.value.telemetry.selectedType)

    // Auto-select picks the vehicle nearest to ЖД вокзал (БЛИЖНИЙ)
    vm.autoSelectNearestVehicle()
    advanceUntilIdle()
    assertEquals("БЛИЖНИЙ", vm.uiState.value.telemetry.selectedVehicle?.boardNumber)

    vm.selectTransportType(TransportType.TROLLEYBUS)
    advanceUntilIdle()
    assertEquals(TransportType.TROLLEYBUS, vm.uiState.value.telemetry.selectedType)

    val initialMode = vm.uiState.value.dspSettings.outputMode
    vm.toggleOutputMode()
    advanceUntilIdle()
    val toggledMode = vm.uiState.value.dspSettings.outputMode
    assertTrue(initialMode != toggledMode)
    assertEquals(DspOutputMode.BASS_ONLY, toggledMode)

    vm.updateLowPassCutoff(120f)
    vm.updateSubBassBoost(30f)
    advanceUntilIdle()
    assertEquals(100f, vm.uiState.value.dspSettings.lowPassCutoffHz, 0.01f)
    assertEquals(24f, vm.uiState.value.dspSettings.subBassBoostDb, 0.01f)

    vm.startTracking()
    vm.stopTracking()
    assertEquals(1, launcher.startCount)
    assertEquals(1, launcher.stopCount)
    assertFalse(vm.uiState.value.telemetry.isTracking)

    collectorJob.cancel()
  }
}
