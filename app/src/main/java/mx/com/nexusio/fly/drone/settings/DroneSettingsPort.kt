package mx.com.nexusio.fly.drone.settings

import mx.com.nexusio.fly.drone.onestop.AvoidanceDirection

enum class Field {
    HEIGHT_LIMIT, DISTANCE_LIMIT_ENABLED, DISTANCE_LIMIT, RTH_HEIGHT, FAILSAFE, AVOID_TYPE,
    AVOID_H_BRAKE, AVOID_H_WARN, AVOID_UP_BRAKE, AVOID_UP_WARN, AVOID_DOWN_BRAKE, AVOID_DOWN_WARN,
    BATTERY_LOW, BATTERY_SERIOUS,
}

/**
 * Lo que la pantalla de Ajustes necesita del dron. Tipos de valor: Int (m, %), Double (m), Boolean, o String para
 * FAILSAFE (GOHOME|HOVER|LANDING) y AVOID_TYPE (BRAKE|BYPASS|CLOSE).
 */
interface DroneSettingsPort {
    /** null = el dron no responde a este ajuste (no disponible). */
    suspend fun read(field: Field): Any?

    /** Lanza con el mensaje de DJI si el dron rechaza el valor. */
    suspend fun write(field: Field, value: Any)

    suspend fun intRange(field: Field): IntRange?
    suspend fun doubleRange(field: Field): ClosedFloatingPointRange<Double>?

    /** Activa o desactiva la evasión en una dirección (el tipo BRAKE la necesita activada). */
    suspend fun setAvoidanceEnabled(direction: AvoidanceDirection, enabled: Boolean)

    suspend fun setHomeToAircraft()

    /**
     * Fija el origen en la posición GPS del control.
     * - [UnsupportedOperationException]: el control no tiene la clave `KeyRcGPSInfo` (no tiene GPS): la opción no sirve.
     * - [RcGpsNoFixException]: el control tiene GPS pero aún sin posición válida (null, inválida o 0/0): reintentar.
     */
    suspend fun setHomeToController()
}

/** El control tiene GPS, pero todavía no una posición válida. Es pasajero: se puede reintentar en unos segundos. */
class RcGpsNoFixException(message: String = "El control aún no tiene GPS") : Exception(message)

/** Reglas puras del GPS del control para «Origen en el control». */
object RcGpsRules {
    /** Códigos de error de DJI que significan «esta clave no existe en este control» (no un fallo pasajero). */
    private val UNSUPPORTED_CODES = setOf(
        "UNSUPPORTED", "REQUEST_HANDLER_NOT_FOUND", "REQUEST_NOT_SUPPORTED_BY_HANDLER", "FEATURE_NOT_SUPPORTED",
        "UNSUPPORTED_COMMAND",
    )

    fun isUnsupportedError(errorCode: String?): Boolean = errorCode?.uppercase() in UNSUPPORTED_CODES

    /** Hay posición utilizable: válida, con coordenadas y distinta de 0/0. */
    fun hasFix(isValid: Boolean?, lat: Double?, lon: Double?): Boolean =
        isValid != false && lat != null && lon != null && !(lat == 0.0 && lon == 0.0)
}
