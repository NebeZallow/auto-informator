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
        <a href="mobile_map.php?marsh_list=1021">Авт 21</a>
        <button onclick="openRoute(2005)">Тролл Т5</button>
      </body></html>
      """.trimIndent(),
    private val marshStopsHtml: String = "<html><body><select id='StopSelect'></select></body></html>",
    private val mobileMapHtml: String = "<html><body><div id='map'></div></body></html>",
    private val markerPostPayload: String = "null",
    private val markerGetPayload: String = "null",
    private val schemeTrackPayload: String = "null",
    private val dynamicPayloads: Map<String, String> = emptyMap(),
    private val mobileMapHttpCode: Int = 200,
    private val markerPostCode: Int = 200,
  ) : CdsVyatkaService {
    var lastMarkerMarshList: String? = null
    var lastSchemeMarshList: String? = null
    var postMobileMapMarshList: String? = null
    var postMarkerCalled = false

    override suspend fun fetchMainPortal(url: String): Response<ResponseBody> =
      Response.success(portalHtml.toResponseBody("text/html".toMediaType()))

    override suspend fun postMobileMap(
      url: String,
      marshList: String,
      marshUnderscore: String,
      referer: String,
    ): Response<ResponseBody> {
      postMobileMapMarshList = marshUnderscore
      return if (mobileMapHttpCode == 200) {
        Response.success(mobileMapHtml.toResponseBody("text/html".toMediaType()))
      } else {
        Response.error(mobileMapHttpCode, "error".toResponseBody("text/plain".toMediaType()))
      }
    }

    override suspend fun fetchMobileMap(
      url: String,
      marshListId: String,
      marshUnderscore: String,
    ): Response<ResponseBody> =
      if (mobileMapHttpCode == 200) {
        Response.success(mobileMapHtml.toResponseBody("text/html".toMediaType()))
      } else {
        Response.error(mobileMapHttpCode, "error".toResponseBody("text/plain".toMediaType()))
      }

    override suspend fun postPrepareMarkerBuss(
      url: String,
      marshUnderscore: String,
      marshList: String,
      xRequestedWith: String,
      referer: String,
    ): Response<ResponseBody> {
      postMarkerCalled = true
      lastMarkerMarshList = marshUnderscore
      return if (markerPostCode == 200) {
        Response.success(markerPostPayload.toResponseBody("application/json".toMediaType()))
      } else {
        Response.error(markerPostCode, "err".toResponseBody("text/plain".toMediaType()))
      }
    }

    override suspend fun getPrepareMarkerBuss(
      url: String,
      marshUnderscore: String,
      marshList: String,
      xRequestedWith: String,
      referer: String,
    ): Response<ResponseBody> {
      lastMarkerMarshList = marshUnderscore
      return Response.success(markerGetPayload.toResponseBody("application/json".toMediaType()))
    }

    override suspend fun postPrepareSchemeTrack(
      url: String,
      marshUnderscore: String,
      marshList: String,
      xRequestedWith: String,
      referer: String,
    ): Response<ResponseBody> {
      lastSchemeMarshList = marshUnderscore
      return Response.success(schemeTrackPayload.toResponseBody("application/json".toMediaType()))
    }

    override suspend fun getPrepareSchemeTrack(
      url: String,
      marshUnderscore: String,
      marshList: String,
      xRequestedWith: String,
      referer: String,
    ): Response<ResponseBody> {
      lastSchemeMarshList = marshUnderscore
      return Response.success(schemeTrackPayload.toResponseBody("application/json".toMediaType()))
    }

    override suspend fun fetchMarshStops(
      url: String,
      marshListId: String,
      marshUnderscore: String,
    ): Response<ResponseBody> =
      Response.success(marshStopsHtml.toResponseBody("text/html".toMediaType()))

    override suspend fun postDynamicUrl(
      url: String,
      params: Map<String, String>,
      xRequestedWith: String,
      referer: String,
    ): Response<ResponseBody> {
      val matched = dynamicPayloads.entries.firstOrNull { url.contains(it.key) }?.value ?: "[]"
      return Response.success(matched.toResponseBody("application/json".toMediaType()))
    }

    override suspend fun fetchDynamicUrl(
      url: String,
      params: Map<String, String>,
      xRequestedWith: String,
      referer: String,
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
  fun `catalog fallback dictionary resolves bus 1000+N and trolleybus 2000+N IDs`() {
    val catalog = KirovRoutesCatalog()
    assertEquals("1001", catalog.resolveFallbackCdsId("1", TransportType.BUS))
    assertEquals("1021", catalog.resolveFallbackCdsId("21", TransportType.BUS))
    assertEquals("1090", catalog.resolveFallbackCdsId("90", TransportType.BUS))
    assertEquals("2001", catalog.resolveFallbackCdsId("Т1", TransportType.TROLLEYBUS))
    assertEquals("2008", catalog.resolveFallbackCdsId("Т8", TransportType.TROLLEYBUS))
  }

  @Test
  fun `loadActiveRoutes parses links and onclick buttons on portal HTML`() = runTest {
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
    assertEquals("1021", buses.first { it.number == "21" }.cdsInternalId)
    assertEquals("1023", buses.first { it.number == "23" }.cdsInternalId)

    val trolleys = repo.loadActiveRoutes(TransportType.TROLLEYBUS, emulationMode = false)
    assertEquals("2005", trolleys.first { it.number == "Т5" }.cdsInternalId)
    assertEquals("2001", trolleys.first { it.number == "Т1" }.cdsInternalId)
  }

  @Test
  fun `fetchVehiclesOnLine posts mobile_map session and calls prepare_marker_buss with non-empty marsh_list`() = runTest {
    val markerJson =
      """
      {"buses":[{"id":"405","gosnum":"А 405 КВ 43","garag":"142","lat":58.601,"lon":49.665,"speed":38,"azimuth":90}]}
      """.trimIndent()
    val mapHtml =
      """
      <html><body>
        <div id="map"></div>
        <script>
          $.post("prepare_marker_buss.php?marsh_list=" + marsh_list);
        </script>
      </body></html>
      """.trimIndent()
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val fakeCds =
      FakeCdsService(
        mobileMapHtml = mapHtml,
        markerPostPayload = markerJson,
      )
    val logger = AppLogger()
    val repo =
      TransitRepositoryImpl(
        cdsService = fakeCds,
        cookieJar = InMemoryCookieJar(),
        parser = CdsResponseParser(moshi),
        overpassClient = mockOverpassClient(),
        overpassParser = OverpassRouteParser(moshi),
        cachedStopsDao = FakeCachedStopsDao(),
        moshi = moshi,
        catalog = catalog,
        emulator = RouteEmulator(),
        logger = logger,
      )
    val route23 = catalog.getRoutesByType(TransportType.BUS).first { it.number == "23" }

    val result = repo.fetchVehiclesOnLine(route23, emulationMode = false)
    assertTrue(fakeCds.postMarkerCalled)
    assertEquals("1023", fakeCds.postMobileMapMarshList)
    assertEquals("1023", fakeCds.lastMarkerMarshList)
    assertTrue(result.isLiveCds)
    assertFalse(result.isEmptyLine)
    assertEquals(1, result.vehicles.size)
    assertEquals("А 405 КВ 43 (гар. №142)", result.vehicles.first().boardNumber)
    assertTrue(logger.logs.value.any { it.tag == "CDS/MarkerRaw" && it.message.contains("405") })
  }

  @Test
  fun `extractAjaxEndpoints strips empty marsh_list query parameter`() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val parser = CdsResponseParser(moshi)
    val script =
      """
      $.post('prepare_marker_buss.php?marsh_list=' + id);
      fetch('rasp.php?MarshSelect=-1&StopSelect=');
      """.trimIndent()
    val endpoints = parser.extractAjaxEndpoints(script)
    assertEquals(1, endpoints.size)
    assertEquals("prepare_marker_buss.php", endpoints.first().cleanPath)
    assertTrue(endpoints.first().paramNames.contains("marsh_list"))
  }

  @Test
  fun `fetchVehiclesOnLine reports 0 active vehicles gracefully when prepare_marker_buss returns null`() = runTest {
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val fakeCds = FakeCdsService(markerPostPayload = "null", markerGetPayload = "[]")
    val repo =
      TransitRepositoryImpl(
        cdsService = fakeCds,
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
    val route = catalog.getRoutesByType(TransportType.BUS).first { it.number == "12" }

    val result = repo.fetchVehiclesOnLine(route, emulationMode = false)
    assertEquals("1012", fakeCds.lastMarkerMarshList)
    assertTrue(result.isLiveCds)
    assertTrue(result.isEmptyLine)
    assertTrue(result.vehicles.isEmpty())
    assertTrue(result.statusMessage?.contains("0 активных бортов") == true)
  }

  @Test
  fun `loadRouteStopScheme parses prepare_scheme_track with non-empty marsh_list and caches in Room`() = runTest {
    val schemeJson =
      """
      [
        {"name": "ЖД вокзал", "lat": 58.5833, "lon": 49.6385},
        {"name": "ЦУМ", "lat": 58.5973, "lon": 49.6631}
      ]
      """.trimIndent()
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val fakeCds = FakeCdsService(schemeTrackPayload = schemeJson)
    val repo =
      TransitRepositoryImpl(
        cdsService = fakeCds,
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
    val route = catalog.getRoutesByType(TransportType.BUS).first { it.number == "21" }

    val firstLoad = repo.loadRouteStopScheme(route)
    assertEquals("1021", fakeCds.lastSchemeMarshList)
    assertEquals("ЦДС prepare_scheme_track", firstLoad.sourceLabel)
    assertEquals(2, firstLoad.forwardStops.size)

    val secondLoad = repo.loadRouteStopScheme(route)
    assertEquals("ЦДС prepare_scheme_track (кэш)", secondLoad.sourceLabel)
  }

  @Test
  fun `loadRouteStopScheme falls back to marsh_stops HTML + Overpass POST FormBody when scheme_track is empty`() = runTest {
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
    val repo =
      TransitRepositoryImpl(
        cdsService = FakeCdsService(marshStopsHtml = marshStopsHtml, schemeTrackPayload = "null"),
        cookieJar = InMemoryCookieJar(),
        parser = CdsResponseParser(moshi),
        overpassClient =
          mockOverpassClient(overpassJson) { req ->
            capturedMethod = req.method
            capturedAccept = req.header("Accept")
          },
        overpassParser = OverpassRouteParser(moshi),
        cachedStopsDao = FakeCachedStopsDao(),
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
  }

  @Test
  fun `InMemoryCookieJar retains and returns session cookies across requests`() {
    val jar = InMemoryCookieJar()
    val portalUrl = "https://m.cdsvyatka.com/".toHttpUrl()
    val mapUrl = "https://m.cdsvyatka.com/prepare_marker_buss.php".toHttpUrl()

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

  @Test
  fun `fetchVehiclesOnLine propagates CancellationException instead of returning UI error`() = runTest {
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val cancellingService =
      object : CdsVyatkaService {
        override suspend fun fetchMainPortal(url: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun postMobileMap(url: String, marshList: String, marshUnderscore: String, referer: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun fetchMobileMap(url: String, marshListId: String, marshUnderscore: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun postPrepareMarkerBuss(url: String, marshUnderscore: String, marshList: String, xRequestedWith: String, referer: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun getPrepareMarkerBuss(url: String, marshUnderscore: String, marshList: String, xRequestedWith: String, referer: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun postPrepareSchemeTrack(url: String, marshUnderscore: String, marshList: String, xRequestedWith: String, referer: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun getPrepareSchemeTrack(url: String, marshUnderscore: String, marshList: String, xRequestedWith: String, referer: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun fetchMarshStops(url: String, marshListId: String, marshUnderscore: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun postDynamicUrl(url: String, params: Map<String, String>, xRequestedWith: String, referer: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun fetchDynamicUrl(url: String, params: Map<String, String>, xRequestedWith: String, referer: String): Response<ResponseBody> =
          throw kotlinx.coroutines.CancellationException("StandaloneCoroutine was cancelled")
      }
    val repo =
      TransitRepositoryImpl(
        cdsService = cancellingService,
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

    var cancelled = false
    try {
      repo.fetchVehiclesOnLine(route, emulationMode = false)
    } catch (_: kotlinx.coroutines.CancellationException) {
      cancelled = true
    }
    assertTrue(cancelled)
  }

  @Test
  fun `overpassClient fails over to backup mirror on timeout`() = runTest {
    var calls = 0
    val okHttp =
      OkHttpClient.Builder()
        .addInterceptor(
          Interceptor { chain ->
            calls++
            if (calls == 1) {
              throw java.net.SocketTimeoutException("timeout")
            }
            OkHttpResponse.Builder()
              .request(chain.request())
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .body("{\"elements\":[]}".toResponseBody("application/json".toMediaType()))
              .build()
          }
        )
        .build()
    val client = OverpassClient(okHttp)
    val res =
      client.executeQuery(
        "[out:json];node(1);",
        mirrors = listOf("https://mirror1.test/api", "https://mirror2.test/api"),
      )
    assertEquals(200, res.httpCode)
    assertEquals("https://mirror2.test/api", res.url)
    assertEquals(2, calls)
  }

  @Test
  fun `fetchVehiclesOnLine falls back to HTTP when HTTPS port 443 refuses connection`() = runTest {
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val calledUrls = mutableListOf<String>()
    val fallbackService =
      object : CdsVyatkaService {
        override suspend fun fetchMainPortal(url: String): Response<ResponseBody> {
          calledUrls += url
          if (url.startsWith("https://")) throw java.net.ConnectException("Failed to connect to port 443")
          return Response.success("<a href='mobile_map.php?marsh_list=1021'>Авт 21</a>".toResponseBody("text/html".toMediaType()))
        }
        override suspend fun postMobileMap(url: String, marshList: String, marshUnderscore: String, referer: String): Response<ResponseBody> {
          calledUrls += url
          if (url.startsWith("https://")) throw java.net.ConnectException("Failed to connect to port 443")
          return Response.success("<html><div id='map'></div></html>".toResponseBody("text/html".toMediaType()))
        }
        override suspend fun fetchMobileMap(url: String, marshListId: String, marshUnderscore: String): Response<ResponseBody> =
          Response.success("<html></html>".toResponseBody("text/html".toMediaType()))
        override suspend fun postPrepareMarkerBuss(url: String, marshUnderscore: String, marshList: String, xRequestedWith: String, referer: String): Response<ResponseBody> {
          calledUrls += url
          return Response.success(
            """{"buses":[{"id":"1","gosnum":"К 111 КК 43","lat":58.60,"lon":49.66,"speed":25,"azimuth":120}]}"""
              .toResponseBody("application/json".toMediaType())
          )
        }
        override suspend fun getPrepareMarkerBuss(url: String, marshUnderscore: String, marshList: String, xRequestedWith: String, referer: String): Response<ResponseBody> =
          Response.success("[]".toResponseBody("application/json".toMediaType()))
        override suspend fun postPrepareSchemeTrack(url: String, marshUnderscore: String, marshList: String, xRequestedWith: String, referer: String): Response<ResponseBody> =
          Response.success("[]".toResponseBody("application/json".toMediaType()))
        override suspend fun getPrepareSchemeTrack(url: String, marshUnderscore: String, marshList: String, xRequestedWith: String, referer: String): Response<ResponseBody> =
          Response.success("[]".toResponseBody("application/json".toMediaType()))
        override suspend fun fetchMarshStops(url: String, marshListId: String, marshUnderscore: String): Response<ResponseBody> =
          Response.success("<html></html>".toResponseBody("text/html".toMediaType()))
        override suspend fun postDynamicUrl(url: String, params: Map<String, String>, xRequestedWith: String, referer: String): Response<ResponseBody> =
          Response.success("[]".toResponseBody("application/json".toMediaType()))
        override suspend fun fetchDynamicUrl(url: String, params: Map<String, String>, xRequestedWith: String, referer: String): Response<ResponseBody> =
          Response.success("[]".toResponseBody("application/json".toMediaType()))
      }

    val repo =
      TransitRepositoryImpl(
        cdsService = fallbackService,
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
    val route21 = catalog.getRoutesByType(TransportType.BUS).first { it.number == "21" }
    val res = repo.fetchVehiclesOnLine(route21, emulationMode = false)

    assertTrue(res.isLiveCds)
    assertEquals(1, res.vehicles.size)
    assertTrue(calledUrls.any { it.startsWith("http://m.cdsvyatka.com/") })
  }
}
