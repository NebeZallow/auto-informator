package com.example

import com.example.domain.geofence.GeofenceEngine
import com.example.domain.geofence.HaversineCalculator
import com.example.domain.model.AnnouncementEvent
import com.example.domain.model.BusStop
import com.example.domain.model.GeofencePhase
import com.example.domain.model.RouteDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeofenceAndHaversineTest {

  private val forwardStops = listOf(
    BusStop("s1", "ЖД вокзал", 58.583344, 49.638512, 0),
    BusStop("s2", "ЦУМ", 58.597352, 49.663189, 1),
  )

  private val reverseStops = listOf(
    BusStop("s2_rev", "ЦУМ", 58.597352, 49.663189, 0),
    BusStop("s1_rev", "ЖД вокзал", 58.583344, 49.638512, 1),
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
  fun `geofence triggers arrival under 40m, guards traffic light dwell, and triggers departure over 55m`() {
    val engine = GeofenceEngine()
    engine.reset(forwardStops, reverseStops)

    // 1. Far away (~110m south) -> APPROACHING
    val farEval = engine.evaluate(
      vehicleLat = 58.58235,
      vehicleLon = 49.638512,
      headingDeg = 42.0,
      speedKmh = 30.0,
      arrivalRadiusMeters = 40.0,
      departureRadiusMeters = 55.0,
      alignByAzimuth = false,
    )!!
    assertEquals(GeofencePhase.APPROACHING, farEval.phase)
    assertNull(farEval.announcement)

    // 2. Inside 40m (~15m away) -> AT_STOP + Arrival announcement + announcedArrival=true
    val arriveEval = engine.evaluate(
      vehicleLat = 58.58345,
      vehicleLon = 49.638512,
      headingDeg = 42.0,
      speedKmh = 10.0,
      arrivalRadiusMeters = 40.0,
      departureRadiusMeters = 55.0,
      alignByAzimuth = false,
    )!!
    assertEquals(GeofencePhase.AT_STOP, arriveEval.phase)
    assertTrue(arriveEval.announcedArrivalForCurrent)
    assertTrue(arriveEval.announcement is AnnouncementEvent.Arrival)
    assertEquals("Остановка ЖД вокзал. Следующая остановка — ЦУМ", arriveEval.announcement?.spokenText)

    // 3. Standing at traffic light inside 48m (<= 55m) -> stays AT_STOP, NO duplicate announcement
    val trafficLightEval = engine.evaluate(
      vehicleLat = 58.58377,
      vehicleLon = 49.638512,
      headingDeg = 42.0,
      speedKmh = 0.0,
      arrivalRadiusMeters = 40.0,
      departureRadiusMeters = 55.0,
      alignByAzimuth = false,
    )!!
    assertEquals(GeofencePhase.AT_STOP, trafficLightEval.phase)
    assertNull(trafficLightEval.announcement)

    // 4. Exit > 55m (~80m away) -> DEPARTED + Departure announcement for next stop ЦУМ
    val departEval = engine.evaluate(
      vehicleLat = 58.58410,
      vehicleLon = 49.638512,
      headingDeg = 42.0,
      speedKmh = 25.0,
      arrivalRadiusMeters = 40.0,
      departureRadiusMeters = 55.0,
      alignByAzimuth = false,
    )!!
    assertEquals(GeofencePhase.DEPARTED, departEval.phase)
    assertTrue(departEval.announcement is AnnouncementEvent.Departure)
    assertEquals(
      "Осторожно, двери закрываются. Следующая остановка — ЦУМ",
      departEval.announcement?.spokenText,
    )
  }

  @Test
  fun `azimuth alignment selects reverse direction when bus drives south-west toward ЖД вокзал`() {
    val engine = GeofenceEngine()
    engine.reset(forwardStops, reverseStops)

    // Bearing from ЦУМ (58.597, 49.663) toward ЖД вокзал (58.583, 49.638) is ~222 degrees
    val eval = engine.evaluate(
      vehicleLat = 58.596,
      vehicleLon = 49.661,
      headingDeg = 222.0,
      speedKmh = 35.0,
      alignByAzimuth = true,
    )!!
    assertEquals(RouteDirection.REVERSE, eval.direction)
  }
}
