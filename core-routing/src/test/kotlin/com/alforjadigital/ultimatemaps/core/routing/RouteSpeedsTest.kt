package com.alforjadigital.ultimatemaps.core.routing

import com.alforjadigital.ultimatemaps.core.geo.LatLon
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteSpeedsTest {
    // 1 km of street at 5 m/s, then 1 km of road at 25 m/s, a point every 100 m or so.
    private val step = 100.0 / 111_195.0
    private val line = (0..20).map { LatLon(40.0 + it * step, -3.0) }
    private val seconds = (0..20).map { if (it <= 10) it * 20.0 else 200.0 + (it - 10) * 4.0 }

    @Test fun `each stretch has the speed the engine gave it`() {
        val s = assertNotNull(RouteSpeeds.of(line, seconds))
        assertEquals(5.0, s.at(500.0), 0.01)
        assertEquals(25.0, s.at(1_500.0), 0.01)
        assertEquals(5.0, s.at(-50.0), 0.01)
        assertEquals(25.0, s.at(9_999.0), 0.01)
    }

    @Test fun `times that are missing or make no sense say nothing`() {
        assertNull(RouteSpeeds.of(line, emptyList()))
        assertNull(RouteSpeeds.of(line, seconds.dropLast(1)))
        assertNull(RouteSpeeds.of(line, seconds.reversed()))
        assertNull(RouteSpeeds.of(line, seconds.map { 0.0 }))
        assertNull(RouteSpeeds.of(line, seconds.map { Double.NaN }))
        assertNull(RouteSpeeds.of(line.take(1), listOf(0.0)))
    }

    private fun encode(p: RoutePlan) = ByteArrayOutputStream().also { RoutePlanCodec.write(DataOutputStream(it), p) }.toByteArray()
    private fun decode(b: ByteArray) = RoutePlanCodec.read(DataInputStream(ByteArrayInputStream(b)))

    @Test fun `the times survive a save, version 4 is still read and a wrong count is refused`() {
        val plan = RoutePlan(line, 2_000.0, 240.0, pointSeconds = seconds)
        val back = decode(encode(plan))
        assertEquals(seconds.size, back.pointSeconds.size)
        assertEquals(240.0, back.pointSeconds.last(), 1e-3)
        val none = encode(plan.copy(pointSeconds = emptyList()))
        val v4 = none.copyOf(none.size - 4).also { it[0] = 4 }
        assertTrue(decode(v4).pointSeconds.isEmpty())
        assertFailsWith<IOException> { decode(encode(plan.copy(pointSeconds = listOf(1.0, 2.0)))) }
    }
}
