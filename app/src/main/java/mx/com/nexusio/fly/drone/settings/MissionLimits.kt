package mx.com.nexusio.fly.drone.settings

import mx.com.nexusio.fly.drone.onestop.flightcore.Vec3
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min

sealed interface LimitDecision {
    object Enough : LimitDecision
    data class Raise(val toM: Int) : LimitDecision
    data class OutOfRange(val neededM: Int, val maxM: Int) : LimitDecision
}

object MissionLimits {
    const val MARGIN_M = 10

    fun decide(neededM: Int, currentM: Int?, range: IntRange?): LimitDecision {
        if (currentM != null && currentM >= neededM) return LimitDecision.Enough
        val to = neededM + MARGIN_M
        if (range != null && neededM > range.last) return LimitDecision.OutOfRange(neededM, range.last)
        return LimitDecision.Raise(min(to, range?.last ?: to))
    }

    fun maxHorizontalDistanceM(points: List<Vec3>, home: Vec3): Int {
        val max = points.maxOfOrNull { hypot(it.x - home.x, it.y - home.y) } ?: return 0
        return ceil(max).toInt()
    }
}
