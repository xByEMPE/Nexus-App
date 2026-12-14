package mx.com.nexusio.fly.drone.onestop

/**
 * Qué decirle al piloto tras preparar Three Stop (failsafe HOVER + evasión [ObstacleAvoidanceSetup.THREE_STOP]):
 * - si falló todo, es la conexión: un solo mensaje;
 * - «no acepta frenar a 2.5 m» si el freno horizontal es el único freno rechazado, o si el dron, leído después, frena a
 *   más de [HOLD_DISTANCE_M] (la distancia a la que Three Stop trabaja de la pala);
 * - el resto de rechazos en una lista, siempre con el failsafe si falló;
 * - una línea si algún cambio no se pudo grabar para restaurarlo (sin serial del dron).
 */
object ThreeStopSetupReport {
    const val BRAKE_TOO_LONG = "El dron no acepta frenar a 2.5 m: Three Stop trabaja a 3.8 m de la pala"
    const val ALL_FAILED = "No se pudo configurar el dron: revisa la conexión"
    const val REJECTED_PREFIX = "El dron rechazó: "
    const val FAILSAFE_STEP = "failsafe HOVER"
    const val NO_SERIAL = "No se pudo leer el serial del dron: estos ajustes no se restaurarán solos al cerrar"
    const val HOLD_DISTANCE_M = 3.8

    private const val HORIZONTAL_BRAKING = "HORIZONTAL braking"

    /** Fallaron el failsafe y los [avoidanceSteps] pasos de evasión. */
    fun allFailed(failsafeFailed: Boolean, avoidance: List<ObstacleAvoidanceSetup.Failure>, avoidanceSteps: Int): Boolean =
        failsafeFailed && avoidance.size >= avoidanceSteps

    /** [horizontalBrakingM]: freno horizontal leído del dron tras la preparación (null si no respondió). */
    fun lines(
        failsafeFailed: Boolean,
        avoidance: List<ObstacleAvoidanceSetup.Failure>,
        avoidanceSteps: Int,
        horizontalBrakingM: Double?,
        restoreUnrecorded: Boolean,
    ): List<String> {
        if (allFailed(failsafeFailed, avoidance, avoidanceSteps)) return listOf(ALL_FAILED)
        val braking = avoidance.filter { it.step.contains("braking") }
        val onlyHorizontal = braking.size == 1 && braking[0].step.startsWith(HORIZONTAL_BRAKING)
        val out = ArrayList<String>()
        if (onlyHorizontal || (horizontalBrakingM != null && horizontalBrakingM > HOLD_DISTANCE_M)) out += BRAKE_TOO_LONG
        val rejected = (if (failsafeFailed) listOf(FAILSAFE_STEP) else emptyList()) +
            avoidance.filterNot { onlyHorizontal && it === braking[0] }.map { it.step }
        if (rejected.isNotEmpty()) out += REJECTED_PREFIX + rejected.joinToString(", ")
        if (restoreUnrecorded) out += NO_SERIAL
        return out
    }
}
