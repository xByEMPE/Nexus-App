package mx.com.nexusio.fly.drone.onestop

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MissionLimitsSetupTest {
    private class FakePort(
        var height: Int? = 300,
        var heightRange: IntRange? = 20..500,
        var distance: Pair<Boolean, Int?>? = true to 500,
        var distanceRange: IntRange? = 15..8000,
        val failHeightWrite: Boolean = false,
        val distanceUnsupported: Boolean = false,
    ) : ReturnHomePort {
        val writes = ArrayList<String>()
        override suspend fun homeLocation(): Pair<Double, Double>? = null
        override suspend fun rthHeightRange(): IntRange? = 20..500
        override suspend fun setFixedHeightPath() = Unit
        override suspend fun setRthHeight(meters: Int) = Unit
        override suspend fun heightLimit() = height
        override suspend fun heightLimitRange() = heightRange
        override suspend fun setHeightLimit(m: Int) {
            if (failHeightWrite) error("drone busy")
            writes += "height $m"
            height = m
        }
        override suspend fun distanceLimit(): Pair<Boolean, Int?>? {
            if (distanceUnsupported) throw UnsupportedOperationException("distance limit not supported")
            return distance
        }
        override suspend fun distanceLimitRange() = distanceRange
        override suspend fun setDistanceLimit(m: Int) {
            writes += "distance $m"
            distance = distance?.copy(second = m)
        }
    }

    @Test
    fun height_enough_noWrite() = runBlocking {
        val port = FakePort(height = 300)
        assertEquals(LimitOutcome.Enough, MissionLimitsSetup.ensureHeight(port, 250))
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun height_raised() = runBlocking {
        val port = FakePort(height = 200)
        assertEquals(LimitOutcome.Raised(240), MissionLimitsSetup.ensureHeight(port, 230))
        assertEquals(listOf("height 240"), port.writes)
    }

    @Test
    fun height_outOfRange_noWrite() = runBlocking {
        val port = FakePort(height = 200, heightRange = 20..500)
        assertEquals(LimitOutcome.OutOfRange(520, 500), MissionLimitsSetup.ensureHeight(port, 520))
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun height_portThrows_failed() = runBlocking {
        val port = FakePort(height = 200, failHeightWrite = true)
        val outcome = MissionLimitsSetup.ensureHeight(port, 230)
        assertTrue(outcome is LimitOutcome.Failed)
        assertEquals("drone busy", (outcome as LimitOutcome.Failed).message)
    }

    @Test
    fun distance_disabled_enough() = runBlocking {
        val port = FakePort(distance = false to 100)
        assertEquals(LimitOutcome.Enough, MissionLimitsSetup.ensureDistance(port, 300))
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun distance_raised() = runBlocking {
        val port = FakePort(distance = true to 120)
        assertEquals(LimitOutcome.Raised(190), MissionLimitsSetup.ensureDistance(port, 180))
        assertEquals(listOf("distance 190"), port.writes)
    }

    @Test
    fun distance_unsupported_failed() = runBlocking {
        val port = FakePort(distanceUnsupported = true)
        assertTrue(MissionLimitsSetup.ensureDistance(port, 180) is LimitOutcome.Failed)
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun height_unreadable_failed_noWrite() = runBlocking {
        val port = FakePort(height = null)
        assertEquals(LimitOutcome.Failed("No se pudo leer el límite del dron"), MissionLimitsSetup.ensureHeight(port, 230))
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun distance_unreadable_failed_noWrite() = runBlocking {
        val port = FakePort(distance = null)
        assertEquals(LimitOutcome.Failed("No se pudo leer el límite del dron"), MissionLimitsSetup.ensureDistance(port, 180))
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun distance_disabled_valueUnreadable_enough() = runBlocking {
        val port = FakePort(distance = false to null)
        assertEquals(LimitOutcome.Enough, MissionLimitsSetup.ensureDistance(port, 300))
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun distance_enabled_valueUnreadable_failed_noWrite() = runBlocking {
        val port = FakePort(distance = true to null)
        assertEquals(LimitOutcome.Failed("No se pudo leer el límite del dron"), MissionLimitsSetup.ensureDistance(port, 180))
        assertTrue(port.writes.isEmpty())
    }
}
