package mx.com.nexusio.fly.drone.onestop

import mx.com.nexusio.fly.drone.settings.LimitDecision
import mx.com.nexusio.fly.drone.settings.MissionLimits
import kotlinx.coroutines.CancellationException

/** Qué pasó al comprobar un límite del dron para la misión. */
sealed interface LimitOutcome {
    /** El límite actual ya alcanza: no se escribió nada. */
    object Enough : LimitOutcome

    /** Se subió el límite a [toM] (el valor previo queda en la restauración pendiente). */
    data class Raised(val toM: Int) : LimitOutcome

    /** La misión necesita [neededM] y el dron solo admite [maxM]: no se escribió nada. */
    data class OutOfRange(val neededM: Int, val maxM: Int) : LimitOutcome

    /** El dron no respondió o rechazó la escritura. */
    data class Failed(val message: String) : LimitOutcome
}

/**
 * Sube los límites de altura y distancia del dron si no alcanzan para la misión (con [MissionLimits.MARGIN_M] de
 * margen). Nunca los baja ni activa o desactiva el límite de distancia; la restauración la hace el restaurador en tierra.
 */
object MissionLimitsSetup {
    /** Un límite que no se puede leer no se toca: escribir a ciegas podría bajar el que puso el piloto. */
    const val UNREADABLE = "No se pudo leer el límite del dron"

    suspend fun ensureHeight(port: ReturnHomePort, neededM: Int): LimitOutcome = guarded {
        val current = port.heightLimit() ?: return@guarded LimitOutcome.Failed(UNREADABLE)
        apply(MissionLimits.decide(neededM, current, port.heightLimitRange())) { port.setHeightLimit(it) }
    }

    /** Con el límite de distancia desactivado no hay nada que subir. */
    suspend fun ensureDistance(port: ReturnHomePort, neededM: Int): LimitOutcome = guarded {
        val (enabled, current) = port.distanceLimit() ?: return@guarded LimitOutcome.Failed(UNREADABLE)
        if (!enabled) return@guarded LimitOutcome.Enough
        if (current == null) return@guarded LimitOutcome.Failed(UNREADABLE)
        apply(MissionLimits.decide(neededM, current, port.distanceLimitRange())) { port.setDistanceLimit(it) }
    }

    private suspend fun apply(decision: LimitDecision, write: suspend (Int) -> Unit): LimitOutcome = when (decision) {
        LimitDecision.Enough -> LimitOutcome.Enough
        is LimitDecision.OutOfRange -> LimitOutcome.OutOfRange(decision.neededM, decision.maxM)
        is LimitDecision.Raise -> {
            write(decision.toM)
            LimitOutcome.Raised(decision.toM)
        }
    }

    private suspend fun guarded(block: suspend () -> LimitOutcome): LimitOutcome = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LimitOutcome.Failed(e.message ?: e.javaClass.simpleName)
    }
}
