package mx.com.nexusio.fly.drone.onestop

import kotlinx.coroutines.runBlocking
import mx.com.nexusio.fly.drone.onestop.ObstacleAvoidanceSetup.Failure
import mx.com.nexusio.fly.drone.onestop.ThreeStopSetupReport.ALL_FAILED
import mx.com.nexusio.fly.drone.onestop.ThreeStopSetupReport.BRAKE_TOO_LONG
import mx.com.nexusio.fly.drone.onestop.ThreeStopSetupReport.NO_SERIAL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreeStopSetupReportTest {
    private val steps = ObstacleAvoidanceSetup.stepCount(ObstacleAvoidanceSetup.THREE_STOP)
    private fun f(step: String) = Failure(step, "rechazado")
    private fun lines(
        failsafe: Boolean = false,
        avoidance: List<Failure> = emptyList(),
        braking: Double? = 2.5,
        noSerial: Boolean = false,
    ) = ThreeStopSetupReport.lines(failsafe, avoidance, steps, braking, noSerial)

    @Test
    fun stepCount_matchesWhatApplyRuns() = runBlocking {
        val failAll = object : ObstacleAvoidancePort {
            override suspend fun setBrakeMode() = throw IllegalStateException()
            override suspend fun setEnabled(direction: AvoidanceDirection, enabled: Boolean) = throw IllegalStateException()
            override suspend fun setBrakingDistance(direction: AvoidanceDirection, meters: Double) = throw IllegalStateException()
            override suspend fun setWarningDistance(direction: AvoidanceDirection, meters: Double) = throw IllegalStateException()
        }
        assertEquals(steps, ObstacleAvoidanceSetup.apply(failAll, ObstacleAvoidanceSetup.THREE_STOP).size)
    }

    @Test
    fun allOk_nothingToSay() {
        assertTrue(lines().isEmpty())
    }

    @Test
    fun onlyHorizontalBrakingFailed_brakeMessage() {
        assertEquals(listOf(BRAKE_TOO_LONG), lines(avoidance = listOf(f("HORIZONTAL braking 2.5 m")), braking = 3.0))
    }

    @Test
    fun failsafeFailure_isAlwaysListed_evenWithBrakeMessage() {
        assertEquals(
            listOf(BRAKE_TOO_LONG, "El dron rechazó: failsafe HOVER"),
            lines(failsafe = true, avoidance = listOf(f("HORIZONTAL braking 2.5 m")), braking = 3.0),
        )
        assertEquals(listOf("El dron rechazó: failsafe HOVER"), lines(failsafe = true))
    }

    @Test
    fun otherBrakingFailuresToo_genericList() {
        val avoidance = listOf(f("HORIZONTAL braking 2.5 m"), f("UPWARD braking 3.0 m"))
        assertEquals(
            listOf("El dron rechazó: HORIZONTAL braking 2.5 m, UPWARD braking 3.0 m"),
            lines(avoidance = avoidance, braking = 2.5),
        )
    }

    @Test
    fun nonBrakingFailuresAlongsideHorizontalBraking_areListed() {
        val avoidance = listOf(f("HORIZONTAL braking 2.5 m"), f("UPWARD warning 10.0 m"))
        assertEquals(
            listOf(BRAKE_TOO_LONG, "El dron rechazó: failsafe HOVER, UPWARD warning 10.0 m"),
            lines(failsafe = true, avoidance = avoidance, braking = 3.0),
        )
    }

    @Test
    fun everyStepFailed_connectionMessageOnly() {
        val all = ObstacleAvoidanceSetup.THREE_STOP.flatMap {
            listOf(f("${it.direction} enabled"), f("${it.direction} braking ${it.brakingM} m"), f("${it.direction} warning ${it.warningM} m"))
        } + f("BRAKE")
        assertTrue(ThreeStopSetupReport.allFailed(true, all, steps))
        assertFalse(ThreeStopSetupReport.allFailed(false, all, steps))
        assertEquals(listOf(ALL_FAILED), lines(failsafe = true, avoidance = all, braking = null, noSerial = true))
    }

    @Test
    fun readBackAbove3_8_brakeMessage_evenWithoutFailures() {
        assertEquals(listOf(BRAKE_TOO_LONG), lines(braking = 4.0))
        assertTrue(lines(braking = 3.8).isEmpty())
        assertTrue(lines(braking = null).isEmpty())
    }

    @Test
    fun noSerial_addsOneLine() {
        assertEquals(listOf(NO_SERIAL), lines(noSerial = true))
    }
}
