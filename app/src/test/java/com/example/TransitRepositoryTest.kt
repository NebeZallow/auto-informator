package com.example

import com.example.data.local.db.CachedRouteStopsDao
import com.example.data.local.db.CachedRouteStopsEntity
import com.example.data.logging.AppLogger
import com.example.data.remote.CdsResponseParser
import com.example.data.remote.CdsVyatkaService
import com.example.data.remote.InMemoryCookieJar
import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassRouteParser
import com.example.data.transit.KirovRoutesCatalog
import com.example.data.transit.RouteEmulator
import com.example.data.transit.TransitRepositoryImpl
import com.example.domain.model.TransportType
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response as OkHttpResponse
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class TransitRepositoryTest {

  private class FakeCachedStopsDao : CachedRouteStopsDao {
    private val map = mutableMapOf<String, CachedRouteStopsEntity>()
    override suspend fun getRouteStops(routeId: String): CachedRouteStopsEntity? = map[routeId]
    override suspend fun saveRouteStops(entity: CachedRouteStopsEntity) {
      map[entity.routeId] = entity
    }
    override suspend fun clearAll() = map.clear()
  }

  private class FakeCdsService(
    private val portalHtml: String =
      """
      <html><body>
        <select name="marshlist" id="marshlist">
          <option value="0">Выберите маршрут</option>
          <option value="1021">Авт 21</option>
          <option value="1033">Тролл Т1</option>
        </select>
      </body></html>
      """.trimIndent(),
    private val marshStopsHtml: String = "<html><body><select id='StopSelect'></select></body></html>",
    private val mobileMapHtml: String = "<html><body><div id='map'></div></body></html>",
    private val dynamicPayloads: Map<String, String> = emptyMap(),
    private val mobileMapHttpCode: Int = 200,
  ) : CdsVyatkaService {
    override suspend fun fetchMainPortal(url: String): Response<ResponseBody> =
      Response.success(portalHtml.toResponseBody("text/html".toMediaType()))

    override suspend fun fetchMarshStops(url: String, marshListId: String): Response<ResponseBody> =
      Response.success(marshStopsHtml.toResponseBody("text/html".toMediaType()))

    override suspend fun fetchMobileMap(url: String, marshListId: String): Response<ResponseBody> =
      if (mobileMapHttpCode == 200) {
        Response.success(mobileMapHtml.toResponseBody("text/html".toMediaType()))
      } else {
        Response.error(mobileMapHttpCode, "error".toResponseBody("text/plain".toMediaType()))
      }

    override suspend fun fetchDynamicUrl(
      url: String,
      params: Map<String, String>,
    ): Response<ResponseBody> {
      val matched = dynamicPayloads.entries.firstOrNull { url.contains(it.key) }?.value ?: "[]"
      return Response.success(matched.toResponseBody("application/json".toMediaType()))
    }
  }

  private fun mockOverpassClient(
    overpassJson: String = "{}",
    onRequest: ((Request) -> Unit)? = null,
  ): OverpassClient {
    val okHttp =
      OkHttpClient.Builder()
        .addInterceptor(
          Interceptor { chain ->
            val req = chain.request()
            onRequest?.invoke(req)
            OkHttpResponse.Builder()
              .request(req)
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .body(overpassJson.toResponseBody("application/json".toMediaType()))
              .build()
          }
        )
        .build()
    return OverpassClient(okHttp)
  }

  @Test
  fun `loadActiveRoutes parses portal select HTML via Jsoup and retains internal marshlist ID`() = runTest {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val repo =
      TransitRepositoryImpl(
        cdsService = FakeCdsService(),
        cookieJar = InMemoryCookieJar(),
        parser = CdsResponseParser(moshi),
        overpassClient = mockOverpassClient(),
        overpassParser = OverpassRouteParser(moshi),
        cachedStopsDao = FakeCachedStopsDao(),
        moshi = moshi,
        catalog = KirovRoutesCatalog(),
        emulator = RouteEmulator(),
        logger = AppLogger(),
      )

    val buses = repo.loadActiveRoutes(TransportType.BUS, emulationMode = false)
    val route21 = buses.first { it.number == "21" }
    assertEquals("1021", route21.cdsInternalId)

    val trolleys = repo.loadActiveRoutes(TransportType.TROLLEYBUS, emulationMode = false)
    val routeT1 = trolleys.first { it.number == "Т1" }
    assertEquals("1033", routeT1.cdsInternalId)
  }

  @Test
  fun `fetchVehiclesOnLine parses live AJAX JSON discovered from mobile_map page`() = runTest {
    val mapHtml =
      """
      <html><body>
        <div id="map"></div>
        <script>
          fetch("ajax_vehicles.php");
        </script>
      </body></html>
      """.trimIndent()
    val ajaxJson =
      """
      {"buses":[{"id":"405","gosnum":"А 405 КВ 43","garag":"142","lat":58.601,"lon":49.665,"speed":38,"azimuth":90}]}
      """.trimIndent()
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val repo =
      TransitRepositoryImpl(
        cdsService =
          FakeCdsService(
            mobileMapHtml = mapHtml,
            dynamicPayloads = mapOf("ajax_vehicles.php" to ajaxJson),
          ),
        cookieJar = InMemoryCookieJar(),
        parser = CdsResponseParser(moshi),
        overpassClient = mockOverpassClient(),
        overpassParser = OverpassRouteParser(moshi),
        cachedStopsDao = FakeCachedStopsDao(),
        moshi = moshi,
        catalog = catalog,
        emulator = RouteEmulator(),
        logger = AppLogger(),
      )
    val route = catalog.getRoutesByType(TransportType.BUS).first()

    val result = repo.fetchVehiclesOnLine(route, emulationMode = false)
    assertTrue(result.isLiveCds)
    assertFalse(result.isEmptyLine)
    assertEquals(1, result.vehicles.size)
    assertEquals("А 405 КВ 43 (гар. №142)", result.vehicles.first().boardNumber)
    assertEquals(38.0, result.vehicles.first().speedKmh, 0.01)
    assertEquals(90.0, result.vehicles.first().headingDeg, 0.01)
  }

  @Test
  fun `fetchVehiclesOnLine reports 0 active vehicles gracefully without network error`() = runTest {
    val emptyMapHtml =
      """
      <html><body>
        <div id="map"></div>
        <script>var marsh = 1021;</script>
      </body></html>
      """.trimIndent()
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val repo =
      TransitRepositoryImpl(
        cdsService = FakeCdsService(mobileMapHtml = emptyMapHtml),
        cookieJar = InMemoryCookieJar(),
        parser = CdsResponseParser(moshi),
        overpassClient = mockOverpassClient(),
        overpassParser = OverpassRouteParser(moshi),
        cachedStopsDao = FakeCachedStopsDao(),
        moshi = moshi,
        catalog = catalog,
        emulator = RouteEmulator(),
        logger = AppLogger(),
      )
    val route = catalog.getRoutesByType(TransportType.BUS).first()

    val result = repo.fetchVehiclesOnLine(route, emulationMode = false)
    assertTrue(result.isLiveCds)
    assertTrue(result.isEmptyLine)
    assertTrue(result.vehicles.isEmpty())
    assertTrue(result.statusMessage?.contains("0 активных бортов") == true)
  }

  @Test
  fun `fetchVehiclesOnLine flags error stub when CDS returns error page`() = runTest {
    val stubHtml = "<html><body>ОЙ. Что-то пошло не так...</body></html>"
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val repo =
      TransitRepositoryImpl(
        cdsService = FakeCdsService(mobileMapHtml = stubHtml),
        cookieJar = InMemoryCookieJar(),
        parser = CdsResponseParser(moshi),
        overpassClient = mockOverpassClient(),
        overpassParser = OverpassRouteParser(moshi),
        cachedStopsDao = FakeCachedStopsDao(),
        moshi = moshi,
        catalog = catalog,
        emulator = RouteEmulator(),
        logger = AppLogger(),
      )
    val route = catalog.getRoutesByType(TransportType.BUS).first()

    val result = repo.fetchVehiclesOnLine(route, emulationMode = false)
    assertFalse(result.isLiveCds)
    assertFalse(result.isEmptyLine)
    assertTrue(result.statusMessage?.contains("заглушку") == true)
  }

  @Test
  fun `loadRouteStopScheme matches marsh_stops HTML with Overpass POST FormBody and caches in Room`() = runTest {
    val marshStopsHtml =
      """
      <html><body>
        <select id="StopSelect">
          <option value="0">Выберите остановку</option>
          <option value="101">ЖД вокзал</option>
          <option value="102">ЦУМ</option>
        </select>
      </body></html>
      """.trimIndent()
    val overpassJson =
      """
      {
        "elements": [
          {"type": "node", "id": 1, "lat": 58.5833, "lon": 49.6385, "tags": {"name": "ЖД вокзал"}},
          {"type": "node", "id": 2, "lat": 58.5973, "lon": 49.6631, "tags": {"name": "ЦУМ"}}
        ]
      }
      """.trimIndent()
    var capturedMethod: String? = null
    var capturedAccept: String? = null

    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val cacheDao = FakeCachedStopsDao()
    val repo =
      TransitRepositoryImpl(
        cdsService = FakeCdsService(marshStopsHtml = marshStopsHtml),
        cookieJar = InMemoryCookieJar(),
        parser = CdsResponseParser(moshi),
        overpassClient =
          mockOverpassClient(overpassJson) { req ->
            capturedMethod = req.method
            capturedAccept = req.header("Accept")
          },
        overpassParser = OverpassRouteParser(moshi),
        cachedStopsDao = cacheDao,
        moshi = moshi,
        catalog = catalog,
        emulator = RouteEmulator(),
        logger = AppLogger(),
      )
    val route = catalog.getRoutesByType(TransportType.BUS).first()

    val firstLoad = repo.loadRouteStopScheme(route)
    assertEquals("POST", capturedMethod)
    assertEquals("*/*", capturedAccept)
    assertEquals("ЦДС marsh_stops + OSM", firstLoad.sourceLabel)
    assertEquals(2, firstLoad.forwardStops.size)
    assertEquals("ЖД вокзал", firstLoad.forwardStops[0].name)
    assertEquals("ЦУМ", firstLoad.forwardStops[1].name)

    val secondLoad = repo.loadRouteStopScheme(route)
    assertEquals("ЦДС marsh_stops + OSM (кэш)", secondLoad.sourceLabel)
    assertEquals(2, secondLoad.forwardStops.size)
  }

  @Test
  fun `InMemoryCookieJar retains and returns session cookies across requests`() {
    val jar = InMemoryCookieJar()
    val portalUrl = "https://m.cdsvyatka.com/".toHttpUrl()
    val mapUrl = "https://m.cdsvyatka.com/mobile_map.php?marshlist=1021".toHttpUrl()

    val sessionCookie =
      Cookie.Builder()
        .name("PHPSESSID")
        .value("kirov_sess_43")
        .domain("m.cdsvyatka.com")
        .path("/")
        .build()

    jar.saveFromResponse(portalUrl, listOf(sessionCookie))
    assertTrue(jar.hasSessionCookies())
    val loaded = jar.loadForRequest(mapUrl)
    assertEquals(1, loaded.size)
    assertEquals("PHPSESSID", loaded.first().name)
    assertEquals("kirov_sess_43", loaded.first().value)
  }

  @Test
  fun `emulation mode returns simulated Kirov vehicles and advances position`() = runTest {
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val repo =
      TransitRepositoryImpl(
        cdsService = FakeCdsService(mobileMapHttpCode = 500),
        cookieJar = InMemoryCookieJar(),
        parser = CdsResponseParser(moshi),
        overpassClient = mockOverpassClient(),
        overpassParser = OverpassRouteParser(moshi),
        cachedStopsDao = FakeCachedStopsDao(),
        moshi = moshi,
        catalog = catalog,
        emulator = RouteEmulator(),
        logger = AppLogger(),
      )
    val route = catalog.getRoutesByType(TransportType.TROLLEYBUS).first()
    val result = repo.fetchVehiclesOnLine(route, emulationMode = true)
    assertFalse(result.isLiveCds)
    assertTrue(result.vehicles.isNotEmpty())

    repo.resetEmulation(route)
    val v0 = result.vehicles.first()
    val v1 = repo.stepEmulation(route, v0)
    assertTrue(v1.isSimulated)
    assertTrue(v1.speedKmh > 0.0)
  }
}
