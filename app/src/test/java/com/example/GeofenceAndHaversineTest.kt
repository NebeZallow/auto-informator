package com.example

import com.example.domain.geofence.GeofenceEngine
import com.example.domain.geofence.HaversineCalculator
import com.example.domain.model.AnnouncementEvent
import com.example.domain.model.BusStop
import com.example.domain.model.GeofencePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeofenceAndHaversineTest {

  private val stops = listOf(
    BusStop("s1", "ЖД вокзал", 58.583344, 49.638512, 0),
    BusStop("s2", "ЦУМ", 58.597352, 49.663189, 1),
  )

  @Test
  fun `haversine calculates accurate distance between Kirov stops`() {
    val meters = HaversineCalculator.distanceMeters(
      58.583344, 49.638512,
      58.597352, 49.663189,
    )
    assertTrue("Expected ~2110m, got $meters", meters in 1950.0..2250.0)
  }

  @Test
  fun `geofence triggers arrival under 40m and departure over 50m with hysteresis`() {
    val engine = GeofenceEngine()
    engine.reset(stops)

    // 1. Far away (~110m south) -> APPROACHING, no announcement
    val farEval = engine.evaluate(58.58235, 49.638512, arrivalRadiusMeters = 38.0, departureRadiusMeters = 50.0)!!
    assertEquals(GeofencePhase.APPROACHING, farEval.phase)
    assertNull(farEval.announcement)

    // 2. Inside 38m (~15m away) -> AT_STOP + Arrival announcement
    val arriveEval = engine.evaluate(58.58345, 49.638512, arrivalRadiusMeters = 38.0, departureRadiusMeters = 50.0)!!
    assertEquals(GeofencePhase.AT_STOP, arriveEval.phase)
    assertTrue(arriveEval.announcement is AnnouncementEvent.Arrival)
    assertEquals("Остановка ЖД вокзал", arriveEval.announcement?.spokenText)

    // 3. Hysteresis check (~43m away, between 38m and 50m) -> stays AT_STOP, no duplicate
    val dwellEval = engine.evaluate(58.58373, 49.638512, arrivalRadiusMeters = 38.0, departureRadiusMeters = 50.0)!!
    assertEquals(GeofencePhase.AT_STOP, dwellEval.phase)
    assertNull(dwellEval.announcement)

    // 4. Exit > 50m (~80m away) -> DEPARTED + Departure announcement for next stop ЦУМ
    val departEval = engine.evaluate(58.58410, 49.638512, arrivalRadiusMeters = 38.0, departureRadiusMeters = 50.0)!!
    assertEquals(GeofencePhase.DEPARTED, departEval.phase)
    assertTrue(departEval.announcement is AnnouncementEvent.Departure)
    assertEquals(
      "Осторожно, двери закрываются. Следующая остановка — ЦУМ",
      departEval.announcement?.spokenText,
    )
  }
}
