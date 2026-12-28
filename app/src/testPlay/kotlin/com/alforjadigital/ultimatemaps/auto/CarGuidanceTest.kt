package com.alforjadigital.ultimatemaps.auto

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import com.alforjadigital.ultimatemaps.core.map.CameraPadding
import com.alforjadigital.ultimatemaps.core.nav.ManeuverInfo
import com.alforjadigital.ultimatemaps.core.nav.NavProblem
import com.alforjadigital.ultimatemaps.core.nav.NavState
import com.alforjadigital.ultimatemaps.core.nav.NavStatus
import com.alforjadigital.ultimatemaps.core.routing.Maneuver
import com.alforjadigital.ultimatemaps.core.routing.TurnType
import com.alforjadigital.ultimatemaps.core.voice.DistanceUnits
import com.alforjadigital.ultimatemaps.nav.NavPhase
import com.alforjadigital.ultimatemaps.nav.NavUi
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

internal fun navState(
    toTurn: Double? = 340.0,
    maneuver: Maneuver = Maneuver(1, TurnType.RIGHT, "Calle Mayor"),
    remaining: Double = 12_340.0,
    seconds: Double = 900.0,
) = NavState(
    status = NavStatus.ON_ROUTE, position = LatLon(40.0, -3.0), bearingDegrees = 0f, traveledMeters = 0.0,
    remainingMeters = remaining, remainingSeconds = seconds, nextManeuver = toTurn?.let { ManeuverInfo(maneuver, it) },
    followingManeuver = null, speedLimitKmh = 50, overSpeedLimit = false, lanes = emptyList(), estimated = false,
    speedMps = 10.0, offRouteMeters = 0.0, routeRevision = 0,
)

class CarGuidanceTest {
    private fun of(ui: NavUi) = CarGuidance.of(ui, DistanceUnits.METRIC)

    private val driving = NavUi(phase = NavPhase.ON_ROUTE, nav = navState(), etaMillis = 600_000L)

    @Test
    fun `there is nothing to show without a trip`() = assertNull(of(NavUi()))

    @Test
    fun `distances use the same steps as the phone`() {
        fun metric(m: Double) = CarDistance.of(m, DistanceUnits.METRIC)
        assertEquals(CarDistance(340.0, CarUnit.METERS), metric(343.0))
        assertEquals(CarDistance(1.2, CarUnit.KILOMETERS_P1), metric(1_234.0))
        assertEquals(CarDistance(123.0, CarUnit.KILOMETERS), metric(123_400.0))
        assertEquals(CarDistance(0.0, CarUnit.METERS), metric(-5.0))
        assertEquals(CarDistance(0.0, CarUnit.METERS), metric(Double.NaN))
        assertEquals(CarDistance(330.0, CarUnit.FEET), CarDistance.of(100.0, DistanceUnits.IMPERIAL))
        assertEquals(CarDistance(1.2, CarUnit.MILES_P1), CarDistance.of(2_000.0, DistanceUnits.IMPERIAL))
        assertEquals(CarDistance(124.0, CarUnit.MILES), CarDistance.of(200_000.0, DistanceUnits.IMPERIAL))
    }

    @Test
    fun `moving a couple of metres changes nothing on screen, passing a step does`() {
        val a = of(driving.copy(nav = navState(toTurn = 342.0)))
        assertEquals(a, of(driving.copy(nav = navState(toTurn = 339.0))))
        assertNotEquals(a, of(driving.copy(nav = navState(toTurn = 329.0))))
    }

    @Test
    fun `live traffic lengthens the time left`() {
        assertEquals(15, of(driving)?.remainingMinutes)
        assertEquals(18, of(driving.copy(trafficFactor = 1.2))?.remainingMinutes)
    }

    @Test
    fun `problems replace the maneuver`() {
        assertNull(of(driving)?.notice)
        assertEquals(CarNotice.RECALCULATING, of(driving.copy(phase = NavPhase.REROUTING))?.notice)
        assertEquals(CarNotice.RECALCULATING, of(driving.copy(phase = NavPhase.OFF_ROUTE))?.notice)
        assertEquals(CarNotice.NO_PERMISSION, of(driving.copy(problem = NavProblem.LOCATION_PERMISSION))?.notice)
        assertEquals(CarNotice.LOCATION_OFF, of(driving.copy(problem = NavProblem.LOCATION_DISABLED))?.notice)
        assertEquals(CarNotice.ARRIVED, of(driving.copy(phase = NavPhase.ARRIVED, problem = NavProblem.LOCATION_DISABLED))?.notice)
    }

    @Test
    fun `a tunnel keeps the next maneuver on screen`() {
        assertNull(of(driving.copy(phase = NavPhase.NO_SIGNAL))?.notice)
        assertEquals(CarNotice.NO_SIGNAL, of(driving.copy(phase = NavPhase.NO_SIGNAL, nav = navState(toTurn = null)))?.notice)
    }

    @Test
    fun `the camera leaves out what the cards of the car cover`() {
        assertEquals(CameraPadding(300, 20, 0, 10), CarMap.coveredPadding(800, 480, 300, 20, 800, 470))
        assertEquals(CameraPadding(0, 0, 0, 0), CarMap.coveredPadding(800, 480, -4, 0, 900, 500))
    }
}
