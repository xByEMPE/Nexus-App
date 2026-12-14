package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.CancellationException
import mx.com.nexusio.fly.drone.onestop.AvoidanceDirection

sealed interface FieldState {
    object Unavailable : FieldState
    data class Value(val v: Any) : FieldState
    data class Saved(val v: Any) : FieldState
    data class Adjusted(val written: Any, val drone: Any) : FieldState
    data class Error(val message: String, val v: Any?) : FieldState
}

/** Lectura, validación y escritura con confirmación de los ajustes del dron. Nunca escribe al cargar. */
class DroneSettingsController(private val port: DroneSettingsPort) {
    private val intRanges = HashMap<Field, IntRange?>()
    private val doubleRanges = HashMap<Field, ClosedFloatingPointRange<Double>?>()

    suspend fun loadAll(): Map<Field, FieldState> {
        val out = LinkedHashMap<Field, FieldState>()
        for (f in Field.values()) {
            val v = safe { port.read(f) }
            out[f] = if (v == null) FieldState.Unavailable else FieldState.Value(v)
            when (f) {
                Field.HEIGHT_LIMIT, Field.DISTANCE_LIMIT, Field.RTH_HEIGHT -> intRanges[f] = safe { port.intRange(f) }
                in AVOID_DISTANCES -> doubleRanges[f] = safe { port.doubleRange(f) }
                else -> Unit
            }
        }
        return out
    }

    fun check(field: Field, value: Any, current: Map<Field, FieldState>): Check {
        fun cur(f: Field): Any? = when (val s = current[f]) {
            is FieldState.Value -> s.v
            is FieldState.Saved -> s.v
            is FieldState.Adjusted -> s.drone
            is FieldState.Error -> s.v
            else -> null
        }
        val invalid = Check.Rejected("Valor no válido")
        return when (field) {
            Field.HEIGHT_LIMIT -> (value as? Int)?.let { SettingsRules.heightLimit(it, intRanges[field], cur(Field.RTH_HEIGHT) as? Int) } ?: invalid
            Field.RTH_HEIGHT -> (value as? Int)?.let { SettingsRules.rthHeight(it, intRanges[field], cur(Field.HEIGHT_LIMIT) as? Int) } ?: invalid
            Field.DISTANCE_LIMIT -> (value as? Int)?.let { SettingsRules.distanceLimit(it, intRanges[field]) } ?: invalid
            Field.BATTERY_LOW -> {
                val low = value as? Int ?: return invalid
                val serious = cur(Field.BATTERY_SERIOUS) as? Int ?: return Check.Ok
                SettingsRules.batteryThresholds(low, serious)
            }
            Field.BATTERY_SERIOUS -> {
                val serious = value as? Int ?: return invalid
                val low = cur(Field.BATTERY_LOW) as? Int ?: return Check.Ok
                SettingsRules.batteryThresholds(low, serious)
            }
            in AVOID_DISTANCES -> (value as? Double)?.let { SettingsRules.avoidanceDistance(it, doubleRanges[field]) } ?: invalid
            else -> Check.Ok
        }
    }

    suspend fun apply(field: Field, value: Any): FieldState {
        try {
            port.write(field, value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return FieldState.Error(e.message ?: e.javaClass.simpleName, null)
        }
        if (field == Field.AVOID_TYPE && value == "BRAKE") {
            for (d in AvoidanceDirection.values()) {
                try {
                    port.setAvoidanceEnabled(d, true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return FieldState.Error(e.message ?: e.javaClass.simpleName, value)
                }
            }
        }
        val back = try {
            port.read(field)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return FieldState.Error("No se pudo confirmar el valor en el dron", value)
        return if (same(value, back)) FieldState.Saved(value) else FieldState.Adjusted(value, back)
    }

    private fun same(a: Any, b: Any): Boolean =
        if (a is Double && b is Double) kotlin.math.abs(a - b) <= 0.01 else a == b

    private suspend fun <T> safe(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private companion object {
        val AVOID_DISTANCES = setOf(
            Field.AVOID_H_BRAKE, Field.AVOID_H_WARN, Field.AVOID_UP_BRAKE, Field.AVOID_UP_WARN,
            Field.AVOID_DOWN_BRAKE, Field.AVOID_DOWN_WARN,
        )
    }
}
