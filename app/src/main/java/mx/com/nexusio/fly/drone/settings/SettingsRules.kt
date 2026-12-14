package mx.com.nexusio.fly.drone.settings

sealed interface Check {
    object Ok : Check
    object NeedsPermitConfirm : Check
    data class Rejected(val reason: String) : Check
}

object SettingsRules {
    const val PERMIT_HEIGHT_M = 120

    /** Opción de tipo de evasión que se ofrece: «Esquivar» (BYPASS) solo si el dron ya lo tiene puesto (spec). */
    fun avoidTypeOffered(choice: String, current: Any?): Boolean = choice != "BYPASS" || current == "BYPASS"

    /**
     * El aviso de permiso se muestra una vez, al pasar de 120 m: solo si el valor nuevo supera 120 m y la altura máxima
     * actual del dron no los superaba (o no se conoce). Quien ya vuela sobre 120 m con permiso no lo vuelve a ver.
     */
    fun crossesPermitHeight(value: Int, currentLimit: Int?): Boolean =
        value > PERMIT_HEIGHT_M && (currentLimit == null || currentLimit <= PERMIT_HEIGHT_M)

    fun heightLimit(value: Int, range: IntRange?, currentRth: Int?, currentLimit: Int? = null): Check {
        if (range != null && value !in range) {
            return Check.Rejected("Fuera del rango del dron: ${range.first}–${range.last} m")
        }
        if (currentRth != null && value < currentRth) {
            return Check.Rejected("La altura máxima no puede quedar por debajo de la altura de regreso ($currentRth m)")
        }
        if (crossesPermitHeight(value, currentLimit)) return Check.NeedsPermitConfirm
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
