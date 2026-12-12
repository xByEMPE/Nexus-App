package mx.com.nexusio.fly.drone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlightTimerTest {
    private var t = 0L
    private val timer = FlightTimer { t }

    @Test fun takeoffAndLandingGiveSeconds() {
        t = 0; assertNull(timer.onFlying(true))
        t = 600_000
        val seg = timer.onFlying(false)!!
        assertEquals(600, seg.seconds)
        assertEquals(0L, seg.startedAtMs)
    }

    @Test fun repeatedTrueDoesNotRestart() {
        t = 1_000; timer.onFlying(true)
        t = 5_000; assertNull(timer.onFlying(true))
        t = 11_000
        val seg = timer.onFlying(false)!!
        assertEquals(1_000L, seg.startedAtMs)
        assertEquals(10, seg.seconds)
    }

    @Test fun landingWithoutTakeoffIsNull() {
        assertNull(timer.onFlying(false))
    }

    @Test fun closeReturnsAccumulatedOfOpenSegment() {
        t = 0; timer.onFlying(true)
        t = 90_000
        assertEquals(90, timer.close()!!.seconds)
        assertNull(timer.close())
    }

    @Test fun closeWithoutFlightIsNull() {
        assertNull(timer.close())
    }

    @Test fun segmentUnderOneSecondIsDropped() {
        t = 0; timer.onFlying(true)
        t = 500
        assertNull(timer.onFlying(false))
    }
}
