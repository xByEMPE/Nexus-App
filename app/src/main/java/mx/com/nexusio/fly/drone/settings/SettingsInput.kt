package mx.com.nexusio.fly.drone.settings

import kotlin.math.roundToLong

/** Resultado de leer el texto que escribió el piloto en una fila numérica de Ajustes. */
sealed interface ParsedInput {
    data class Ok(val value: Any) : ParsedInput
    data class Invalid(val reason: Reason) : ParsedInput

    enum class Reason { EMPTY, NOT_INTEGER, NOT_NUMBER }
}

/**
 * Conversión entre lo que muestra la pantalla de Ajustes y los tipos que esperan [DroneSettingsController] y el puerto:
 * Int para alturas, distancia y batería; Double para las distancias de evasión.
 */
object SettingsInput {
    val INT_FIELDS = setOf(
        Field.HEIGHT_LIMIT, Field.DISTANCE_LIMIT, Field.RTH_HEIGHT, Field.BATTERY_LOW, Field.BATTERY_SERIOUS,
    )
    val DOUBLE_FIELDS = setOf(
        Field.AVOID_H_BRAKE, Field.AVOID_H_WARN, Field.AVOID_UP_BRAKE, Field.AVOID_UP_WARN,
        Field.AVOID_DOWN_BRAKE, Field.AVOID_DOWN_WARN,
    )

    /** Texto de un campo numérico al tipo de su ajuste. Acepta coma decimal en las distancias de evasión. */
    fun parseNumber(field: Field, text: String): ParsedInput {
        val t = text.trim()
        if (t.isEmpty()) return ParsedInput.Invalid(ParsedInput.Reason.EMPTY)
        return when (field) {
            in INT_FIELDS -> t.toIntOrNull()?.let { ParsedInput.Ok(it) }
                ?: ParsedInput.Invalid(ParsedInput.Reason.NOT_INTEGER)
            in DOUBLE_FIELDS -> t.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }?.let { ParsedInput.Ok(it) }
                ?: ParsedInput.Invalid(ParsedInput.Reason.NOT_NUMBER)
            else -> ParsedInput.Invalid(ParsedInput.Reason.NOT_NUMBER)
        }
    }

    /** Número para mostrar: 3.0 → "3", 2.5 → "2.5" (hasta 2 decimales, sin depender del idioma del teléfono). */
    fun format(value: Any): String = when (value) {
        is Double -> {
            val r = (value * 100).roundToLong() / 100.0
            if (r % 1.0 == 0.0) r.toLong().toString() else r.toString()
        }
        is Float -> format(value.toDouble())
        else -> value.toString()
    }

    /** Valor del dron que representa un estado (null si no hay ninguno). */
    fun valueOf(state: FieldState?): Any? = when (state) {
        is FieldState.Value -> state.v
        is FieldState.Saved -> state.v
        is FieldState.Adjusted -> state.drone
        is FieldState.Error -> state.v
        else -> null
    }

    /**
     * Estado que se guarda para las validaciones cruzadas tras aplicar: si la escritura falló sin valor conocido,
     * se conserva el estado anterior (el dron sigue teniendo su último valor).
     */
    fun known(previous: FieldState?, result: FieldState): FieldState =
        if (result is FieldState.Error && result.v == null && previous != null) previous else result
}
