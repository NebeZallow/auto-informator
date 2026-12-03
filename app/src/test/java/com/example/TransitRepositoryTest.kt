package com.example

import com.example.data.local.db.CachedRouteStopsDao
import com.example.data.local.db.CachedRouteStopsEntity
import com.example.data.logging.AppLogger
import com.example.data.remote.BustimeParser
import com.example.data.remote.BustimeService
import com.example.data.remote.BustimeSocketClient
import com.example.data.remote.InMemoryCookieJar
import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassRouteParser
import com.example.data.transit.KirovRoutesCatalog
import com.example.data.transit.TransitRepositoryImpl
import com.example.domain.model.BusStop
import com.example.domain.model.TransportType
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response as OkHttpResponse
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.net.SocketTimeoutException

class TransitRepositoryTest {

  private class FakeCachedStopsDao : CachedRouteStopsDao {
    private val map = mutableMapOf<String, CachedRouteStopsEntity>()
    override suspend fun getRouteStops(routeId: String): CachedRouteStopsEntity? = map[routeId]
    override suspend fun saveRouteStops(entity: CachedRouteStopsEntity) {
      map[entity.routeId] = entity
    }
    override suspend fun clearAll() = map.clear()
  }

  private class FakeBustimeService(
    private val cityHtml: String =
      """
      <html><head><script>var us_city = 27;</script></head><body>
        <a href="/kirov/bus-21/" data-bus-id="521" title="Автобус 21">21</a>
        <a href="/kirov/trolleybus-1/" data-bus-id="601" title="Троллейбус 1">Т1</a>
      </body></html>
      """.trimIndent(),
    private val routePagesByUrlPart: Map<String, String> = emptyMap(),
    private val scriptsByUrlPart: Map<String, String> = emptyMap(),
    private val ajaxPayloadsByUrlPart: Map<String, String> = emptyMap(),
    private val ajaxHttpCode: Int = 200,
    private val ajaxErrorBody: String = "",
  ) : BustimeService {
    var lastAjaxUrl: String? = null
    var lastAjaxParams: Map<String, String> = emptyMap()
    var lastAjaxHeaders: Map<String, String> = emptyMap()

    override suspend fun fetchPage(
      url: String,
      referer: String,
      accept: String,
    ): Response<ResponseBody> {
      scriptsByUrlPart.entries.firstOrNull { url.contains(it.key) }?.let {
        return Response.success(it.value.toResponseBody("application/javascript".toMediaType()))
      }
      routePagesByUrlPart.entries.firstOrNull { url.contains(it.key) }?.let {
        return Response.success(it.value.toResponseBody("text/html".toMediaType()))
      }
      if (url.trimEnd('/').endsWith("/kirov")) {
        return Response.success(cityHtml.toResponseBody("text/html".toMediaType()))
      }
      return Response.success("<html><body><script>var city_id=27;</script></body></html>".toResponseBody("text/html".toMediaType()))
    }

    override suspend fun fetchDynamicGet(
      url: String,
      params: Map<String, String>,
      headers: Map<String, String>,
    ): Response<ResponseBody> {
      lastAjaxUrl = url
      lastAjaxParams = params
      lastAjaxHeaders = headers
      if (ajaxHttpCode != 200) {
        return Response.error(ajaxHttpCode, ajaxErrorBody.toResponseBody("text/plain".toMediaType()))
      }
      val matched = ajaxPayloadsByUrlPart.entries.firstOrNull { url.contains(it.key) }?.value ?: "[]"
      return Response.success(matched.toResponseBody("application/json".toMediaType()))
    }

    override suspend fun postDynamicForm(
      url: String,
      fields: Map<String, String>,
      headers: Map<String, String>,
    ): Response<ResponseBody> {
      lastAjaxUrl = url
      lastAjaxParams = fields
      lastAjaxHeaders = headers
      if (ajaxHttpCode != 200) {
        return Response.error(ajaxHttpCode, ajaxErrorBody.toResponseBody("text/plain".toMediaType()))
      }
      val matched = ajaxPayloadsByUrlPart.entries.firstOrNull { url.contains(it.key) }?.value ?: "[]"
      return Response.success(matched.toResponseBody("application/json".toMediaType()))
    }

    override suspend fun postDynamicRaw(
      url: String,
      body: RequestBody,
      headers: Map<String, String>,
    ): Response<ResponseBody> =
      Response.success("{}".toResponseBody("application/json".toMediaType()))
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

  private fun buildRepo(
    bustimeService: BustimeService,
    overpassClient: OverpassClient = mockOverpassClient(),
    cachedStopsDao: CachedRouteStopsDao = FakeCachedStopsDao(),
    logger: AppLogger = AppLogger(),
  ): TransitRepositoryImpl {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val parser = BustimeParser(moshi)
    val socketClient = BustimeSocketClient(OkHttpClient(), parser, logger)
    return TransitRepositoryImpl(
      bustimeService = bustimeService,
      bustimeParser = parser,
      bustimeSocketClient = socketClient,
      cookieJar = InMemoryCookieJar(),
      overpassClient = overpassClient,
      overpassParser = OverpassRouteParser(moshi),
      cachedStopsDao = cachedStopsDao,
      moshi = moshi,
      catalog = KirovRoutesCatalog(),
      logger = logger,
    )
  }

  @Test
  fun `catalog generates Bustime candidate slugs for buses and trolleybuses`() {
    val catalog = KirovRoutesCatalog()
    assertEquals(listOf("bus-21"), catalog.buildBustimeCandidateSlugs("21", TransportType.BUS))
    assertTrue(catalog.buildBustimeCandidateSlugs("К46", TransportType.BUS).contains("bus-k46"))
    assertEquals(
      listOf("trolleybus-1", "trolleybus-t1"),
      catalog.buildBustimeCandidateSlugs("Т1", TransportType.TROLLEYBUS),
    )
  }

  @Test
  fun `loadActiveRoutes parses Bustime Kirov city links and bus IDs`() = runTest {
    val repo = buildRepo(FakeBustimeService())

    val buses = repo.loadActiveRoutes(TransportType.BUS)
    val bus21 = buses.first { it.number == "21" }
    assertEquals("bus-21", bus21.bustimeSlug)
    assertEquals("521", bus21.bustimeBusId)

    val trolleys = repo.loadActiveRoutes(TransportType.TROLLEYBUS)
    val t1 = trolleys.first { it.number == "Т1" }
    assertEquals("trolleybus-1", t1.bustimeSlug)
    assertEquals("601", t1.bustimeBusId)
  }

  @Test
  fun `fetchVehiclesOnLine extracts city_id, bus_id, AJAX endpoint and parses vehicles`() = runTest {
    val route21Html =
      """
      <html><head>
        <script>
          var us_city = 27;
          var bus_id = 521;
          var csrfmiddlewaretoken = "token1234567890abcd";
          $.get("/ajax/bdata/", {city_id: us_city, bus_id: bus_id});
        </script>
      </head><body></body></html>
      """.trimIndent()
    val bdataJson =
      """
      {
        "bdata": {
          "521": [
            {"u": "v1", "gosnum": "А 405 КВ 43", "garag": "142", "lat": 58.6012, "lon": 49.6651, "s": 38, "d": 90}
          ],
          "999": [
            {"u": "other", "gosnum": "ЧУЖОЙ", "lat": 58.6020, "lon": 49.6660, "s": 20, "d": 180}
          ]
        }
      }
      """.trimIndent()

    val fakeService =
      FakeBustimeService(
        routePagesByUrlPart = mapOf("bus-21" to route21Html),
        ajaxPayloadsByUrlPart = mapOf("/ajax/bdata/" to bdataJson),
      )
    val logger = AppLogger()
    val repo = buildRepo(fakeService, logger = logger)
    val route21 = repo.getRoutes(TransportType.BUS).first { it.number == "21" }

    val res = repo.fetchVehiclesOnLine(route21)
    assertTrue(res.isLiveCds)
    assertFalse(res.isEmptyLine)
    assertEquals(1, res.vehicles.size)
    assertEquals("А 405 КВ 43 (борт 142)", res.vehicles.first().boardNumber)
    assertEquals(38.0, res.vehicles.first().speedKmh, 0.01)
    assertEquals(90.0, res.vehicles.first().headingDeg, 0.01)
    assertEquals("27", fakeService.lastAjaxParams["city_id"])
    assertEquals("521", fakeService.lastAjaxParams["bus_id"])
    assertTrue(logger.logs.value.any { it.tag == "Bustime/Route" && it.message.contains("bus_id=521") })
  }

  @Test
  fun `fetchVehiclesOnLine inspects external JS bundle when route HTML has no inline AJAX path`() = runTest {
    val routeHtml =
      """
      <html><head>
        <script>var city_id = 27; var bus_id = 601;</script>
        <script src="/static/js/bustime-app.js"></script>
      </head><body></body></html>
      """.trimIndent()
    val externalJs =
      """
      function pollBus() {
        fetch('/ajax/bus/?city_id=' + city_id + '&bus_id=' + bus_id);
      }
      """.trimIndent()
    val vehiclesJson =
      """{"vehicles":[{"id":"t1_1","g":"Тролль 07","lat":58.6035,"lon":49.6671,"speed":24,"azimuth":180}]}"""

    val fakeService =
      FakeBustimeService(
        routePagesByUrlPart = mapOf("trolleybus-1" to routeHtml),
        scriptsByUrlPart = mapOf("bustime-app.js" to externalJs),
        ajaxPayloadsByUrlPart = mapOf("/ajax/bus/" to vehiclesJson),
      )
    val repo = buildRepo(fakeService)
    val routeT1 = repo.getRoutes(TransportType.TROLLEYBUS).first { it.number == "Т1" }

    val res = repo.fetchVehiclesOnLine(routeT1)
    assertTrue(res.isLiveCds)
    assertEquals(1, res.vehicles.size)
    assertEquals("Тролль 07", res.vehicles.first().boardNumber)
  }

  @Test
  fun `BustimeParser parses Socket_IO 42 frames and swapped coordinates cleanly`() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val parser = BustimeParser(moshi)
    val frame =
      """42["bdata",{"521":[{"u":"b77","g":"Е 777 КХ 43","y":49.6671,"x":58.6035,"s":42,"dir":270}]}]"""

    val vehicles =
      parser.parseVehiclesPayload(
        rawPayload = frame,
        routeId = "bus_21",
        routeNumber = "21",
        transportType = TransportType.BUS,
        targetBusId = "521",
      )
    assertEquals(1, vehicles.size)
    assertEquals(58.6035, vehicles.first().latitude, 0.0001)
    assertEquals(49.6671, vehicles.first().longitude, 0.0001)
    assertEquals(42.0, vehicles.first().speedKmh, 0.01)
  }

  @Test
  fun `fetchVehiclesOnLine logs HTTP status and first 200 chars of response on server error`() = runTest {
    val routeHtml =
      """<html><script>var city_id=27; var bus_id=521; $.get("/ajax/bdata/");</script></html>"""
    val longErr = "ERR_BUSTIME_UPSTREAM_" + "X".repeat(250)
    val fakeService =
      FakeBustimeService(
        routePagesByUrlPart = mapOf("bus-21" to routeHtml),
        ajaxHttpCode = 502,
        ajaxErrorBody = longErr,
      )
    val logger = AppLogger()
    val repo = buildRepo(fakeService, logger = logger)
    val route21 = repo.getRoutes(TransportType.BUS).first { it.number == "21" }

    val res = repo.fetchVehiclesOnLine(route21)
    assertFalse(res.isLiveCds)
    assertTrue(res.statusMessage?.contains("HTTP 502") == true)
    val errLog = logger.logs.value.firstOrNull { it.tag == "Bustime/AJAX" }?.message.orEmpty()
    assertTrue(errLog.contains("HTTP 502"))
    assertTrue(errLog.contains("ERR_BUSTIME_UPSTREAM_"))
    val snippetAfterMarker = errLog.substringAfter("Ответ[0..200]: ")
    assertTrue(snippetAfterMarker.length <= 200)
  }

  @Test
  fun `fetchVehiclesOnLine reports 0 active vehicles when Bustime returns empty payload`() = runTest {
    val routeHtml =
      """<html><script>var city_id=27; var bus_id=512; $.get("/ajax/bdata/");</script></html>"""
    val fakeService =
      FakeBustimeService(
        routePagesByUrlPart = mapOf("bus-12" to routeHtml),
        ajaxPayloadsByUrlPart = mapOf("/ajax/bdata/" to """{"bdata":{}}"""),
      )
    val repo = buildRepo(fakeService)
    val route12 = repo.getRoutes(TransportType.BUS).first { it.number == "12" }

    val res = repo.fetchVehiclesOnLine(route12)
    assertTrue(res.isLiveCds)
    assertTrue(res.isEmptyLine)
    assertTrue(res.vehicles.isEmpty())
    assertTrue(res.statusMessage?.contains("0 активных бортов") == true)
  }

  @Test
  fun `loadRouteStopScheme preserves existing Room cache and falls back to Overpass`() = runTest {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val dao = FakeCachedStopsDao()
    val cachedStops = listOf(
      BusStop("s1", "ЖД вокзал", 58.5833, 49.6385, 0),
      BusStop("s2", "ЦУМ", 58.5973, 49.6631, 1),
    )
    dao.saveRouteStops(
      CachedRouteStopsEntity(
        routeId = "bus_21",
        routeNumber = "21",
        transportType = "bus",
        forwardStopsJson = CachedRouteStopsEntity.encodeStops(moshi, cachedStops),
        reverseStopsJson = CachedRouteStopsEntity.encodeStops(moshi, cachedStops.reversed()),
        sourceLabel = "ЦДС marsh_stops + OSM",
      )
    )
    val repo = buildRepo(FakeBustimeService(), cachedStopsDao = dao)
    val route21 = repo.getRoutes(TransportType.BUS).first { it.number == "21" }

    val cachedResult = repo.loadRouteStopScheme(route21)
    assertEquals("ЦДС marsh_stops + OSM (кэш)", cachedResult.sourceLabel)
    assertEquals(2, cachedResult.forwardStops.size)

    // For a route not in cache, falls back to Overpass
    var capturedMethod: String? = null
    val overpassJson =
      """
      {
        "elements": [
          {"type": "relation", "id": 10, "members": [
            {"type": "node", "ref": 1, "role": "stop"},
            {"type": "node", "ref": 2, "role": "stop"}
          ]},
          {"type": "node", "id": 1, "lat": 58.5833, "lon": 49.6385, "tags": {"name": "ЖД вокзал"}},
          {"type": "node", "id": 2, "lat": 58.5973, "lon": 49.6631, "tags": {"name": "ЦУМ"}}
        ]
      }
      """.trimIndent()
    val repoOverpass =
      buildRepo(
        bustimeService = FakeBustimeService(),
        overpassClient = mockOverpassClient(overpassJson) { req -> capturedMethod = req.method },
        cachedStopsDao = FakeCachedStopsDao(),
      )
    val route12 = repoOverpass.getRoutes(TransportType.BUS).first { it.number == "12" }
    val overpassResult = repoOverpass.loadRouteStopScheme(route12)
    assertEquals("POST", capturedMethod)
    assertEquals("OSM Overpass", overpassResult.sourceLabel)
    assertEquals(2, overpassResult.forwardStops.size)
  }

  @Test
  fun `InMemoryCookieJar retains and returns session cookies for Bustime`() {
    val jar = InMemoryCookieJar()
    val cityUrl = "https://ru.busti.me/kirov/".toHttpUrl()
    val ajaxUrl = "https://ru.busti.me/ajax/bdata/".toHttpUrl()

    val sessionCookie =
      Cookie.Builder()
        .name("sessionid")
        .value("kirov_bustime_43")
        .domain("ru.busti.me")
        .path("/")
        .build()

    jar.saveFromResponse(cityUrl, listOf(sessionCookie))
    assertTrue(jar.hasSessionCookies())
    val loaded = jar.loadForRequest(ajaxUrl)
    assertEquals(1, loaded.size)
    assertEquals("sessionid", loaded.first().name)
    assertEquals("kirov_bustime_43", loaded.first().value)
  }

  @Test
  fun `fetchVehiclesOnLine propagates CancellationException cleanly`() = runTest {
    val cancellingService =
      object : BustimeService {
        override suspend fun fetchPage(url: String, referer: String, accept: String): Response<ResponseBody> =
          throw CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun fetchDynamicGet(url: String, params: Map<String, String>, headers: Map<String, String>): Response<ResponseBody> =
          throw CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun postDynamicForm(url: String, fields: Map<String, String>, headers: Map<String, String>): Response<ResponseBody> =
          throw CancellationException("StandaloneCoroutine was cancelled")
        override suspend fun postDynamicRaw(url: String, body: RequestBody, headers: Map<String, String>): Response<ResponseBody> =
          throw CancellationException("StandaloneCoroutine was cancelled")
      }
    val repo = buildRepo(cancellingService)
    val route = repo.getRoutes(TransportType.BUS).first()

    var cancelled = false
    try {
      repo.fetchVehiclesOnLine(route)
    } catch (_: CancellationException) {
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
              throw SocketTimeoutException("timeout")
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
}
