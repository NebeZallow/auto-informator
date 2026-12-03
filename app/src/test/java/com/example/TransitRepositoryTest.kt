package com.example

import com.example.data.logging.AppLogger
import com.example.data.remote.CdsResponseParser
import com.example.data.remote.CdsVyatkaService
import com.example.data.transit.KirovRoutesCatalog
import com.example.data.transit.RouteEmulator
import com.example.data.transit.TransitRepositoryImpl
import com.example.domain.model.TransportType
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class TransitRepositoryTest {

  private class FakeCdsService(
    private val vehiclesJson: String,
    private val code: Int = 200,
  ) : CdsVyatkaService {
    override suspend fun fetchVehicles(
      url: String,
      routeNumber: String,
      transportTypeCode: String,
      headers: Map<String, String>,
    ): Response<ResponseBody> =
      if (code == 200) {
        Response.success(vehiclesJson.toResponseBody("application/json".toMediaType()))
      } else {
        Response.error(code, "err".toResponseBody("text/plain".toMediaType()))
      }

    override suspend fun fetchRoutesCatalog(url: String, headers: Map<String, String>) =
      Response.success("{}".toResponseBody("application/json".toMediaType()))

    override suspend fun fetchRouteStops(
      url: String,
      routeNumber: String,
      headers: Map<String, String>,
    ) = Response.success("[]".toResponseBody("application/json".toMediaType()))
  }

  @Test
  fun `fetchVehiclesOnLine parses live CDS Vyatka JSON payload`() = runTest {
    val json = """
      {"buses":[{"id":"405","gosnum":"А 405 КВ 43","lat":58.601,"lon":49.665,"speed":38,"course":90}]}
    """.trimIndent()
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val repo = TransitRepositoryImpl(
      cdsService = FakeCdsService(json),
      parser = CdsResponseParser(moshi),
      catalog = catalog,
      emulator = RouteEmulator(),
      logger = AppLogger(),
    )
    val route = catalog.getRoutesByType(TransportType.BUS).first()

    val result = repo.fetchVehiclesOnLine(route, emulationMode = false)
    assertTrue(result.isLiveCds)
    assertEquals(1, result.vehicles.size)
    assertEquals("А 405 КВ 43", result.vehicles.first().boardNumber)
    assertEquals(38.0, result.vehicles.first().speedKmh, 0.01)
  }

  @Test
  fun `emulation mode returns simulated Kirov vehicles and advances position`() = runTest {
    val catalog = KirovRoutesCatalog()
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val repo = TransitRepositoryImpl(
      cdsService = FakeCdsService("", code = 500),
      parser = CdsResponseParser(moshi),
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
