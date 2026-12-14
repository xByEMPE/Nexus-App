package mx.com.nexusio.fly.drone.settings

sealed interface Check {
    object Ok : Check
    object NeedsPermitConfirm : Check
    data class Rejected(val reason: String) : Check
}

object SettingsRules {
    const val PERMIT_HEIGHT_M = 120

    fun heightLimit(value: Int, range: IntRange?, currentRth: Int?): Check {
        if (range != null && value !in range) {
            return Check.Rejected("Fuera del rango del dron: ${range.first}–${range.last} m")
        }
        if (currentRth != null && value < currentRth) {
            return Check.Rejected("La altura máxima no puede quedar por debajo de la altura de regreso ($currentRth m)")
        }
        if (value > PERMIT_HEIGHT_M) return Check.NeedsPermitConfirm
        return Check.Ok
    }

    fun rthHeight(value: Int, range: IntRange?, heightLimit: Int?): Check {
        if (range != null && value !in range) {
            return Check.Rejected("Fuera del rango del dron: ${range.first}–${range.last} m")
        }
        if (heightLimit != null && value > heightLimit) {
            return Check.Rejected("La altura de regreso no puede pasar la altura máxima ($heightLimit m)")
        }
        return Check.Ok
    }

    fun distanceLimit(value: Int, range: IntRange?): Check {
        if (range != null && value !in range) {
            return Check.Rejected("Fuera del rango del dron: ${range.first}–${range.last} m")
        }
        return Check.Ok
    }

    fun batteryThresholds(low: Int, serious: Int): Check =
        if (serious < low) Check.Ok
        else Check.Rejected("El nivel crítico debe ser menor que el de aviso")

    fun avoidanceDistance(value: Double, range: ClosedFloatingPointRange<Double>?): Check {
        if (range != null && value !in range) {
            return Check.Rejected("Fuera del rango del dron: ${range.start}–${range.endInclusive} m")
        }
        return Check.Ok
    }
}
