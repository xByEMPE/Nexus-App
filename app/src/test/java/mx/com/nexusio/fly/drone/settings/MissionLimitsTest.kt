package mx.com.nexusio.fly.drone.settings

import mx.com.nexusio.fly.drone.onestop.flightcore.Vec3
import org.junit.Assert.assertEquals
import org.junit.Test

class MissionLimitsTest {
    @Test fun limits_enough() = assertEquals(LimitDecision.Enough, MissionLimits.decide(neededM = 190, currentM = 200, range = 20..500))
    @Test fun limits_raisesWithMargin() = assertEquals(LimitDecision.Raise(240), MissionLimits.decide(230, 200, 20..500))
    @Test fun limits_raiseCappedAtRangeMax() = assertEquals(LimitDecision.Raise(500), MissionLimits.decide(495, 200, 20..500))
    @Test fun limits_outOfRange() = assertEquals(LimitDecision.OutOfRange(520, 500), MissionLimits.decide(520, 200, 20..500))
    @Test fun limits_unknownCurrent_raises() = assertEquals(LimitDecision.Raise(240), MissionLimits.decide(230, null, 20..500))
    @Test fun limits_maxHorizontalDistance() = assertEquals(50, MissionLimits.maxHorizontalDistanceM(listOf(Vec3(30.0, 40.0, 100.0), Vec3(-10.0, 0.0, 5.0)), Vec3(0.0, 0.0, 0.0)))
    @Test fun limits_maxHorizontalDistance_roundsUp() = assertEquals(11, MissionLimits.maxHorizontalDistanceM(listOf(Vec3(10.2, 0.0, 0.0)), Vec3(0.0, 0.0, 0.0)))
    @Test fun limits_maxHorizontalDistance_empty() = assertEquals(0, MissionLimits.maxHorizontalDistanceM(emptyList(), Vec3(0.0, 0.0, 0.0)))
}
