package mx.com.nexusio.fly.drone.onestop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtkModeTest {
    private val fixed = RtkStatus(enabled = true, connected = true, healthy = true)

    @Test
    fun withoutThePilotOptInThePlanNeverUsesRtkMargins() {
        assertEquals(RtkDecision.OFF, RtkMode.decide(optIn = false, status = fixed))
        assertEquals(RtkDecision.OFF, RtkMode.decide(optIn = false, status = null))
        assertFalse(RtkDecision.OFF.usesRtkMargins)
    }

    @Test
    fun optInOnlyCountsWhenTheDroneConfirmsAHealthyRtk() {
        assertEquals(RtkDecision.CONFIRMED, RtkMode.decide(true, fixed))
        assertTrue(RtkDecision.CONFIRMED.usesRtkMargins)
        for (s in listOf(null, fixed.copy(enabled = false), fixed.copy(connected = false), fixed.copy(healthy = false))) {
            assertEquals("$s", RtkDecision.NOT_CONFIRMED, RtkMode.decide(true, s))
        }
        assertFalse(RtkDecision.NOT_CONFIRMED.usesRtkMargins)
    }

    @Test
    fun losingRtkPausesOnlyAPlanMadeWithRtkMargins() {
        assertTrue(RtkMode.shouldPause(planUsesRtk = true, status = fixed.copy(healthy = false)))
        assertTrue(RtkMode.shouldPause(planUsesRtk = true, status = null))
        assertFalse(RtkMode.shouldPause(planUsesRtk = true, status = fixed))
        assertFalse(RtkMode.shouldPause(planUsesRtk = false, status = null))
    }
}
