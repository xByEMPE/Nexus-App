package mx.com.nexusio.fly.license

import org.json.JSONArray

/**
 * Textos de licencia para el piloto (en español, nunca el código crudo del servidor) y las reglas puras que usa
 * la pantalla principal: qué métodos deja elegir el paquete y qué `asset_id` corresponde a la turbina elegida.
 */
object LicenseMessages {

    const val TURBINE_NOT_FOUND = "No se encontró la turbina en el proyecto."

    private val ALL_METHODS = setOf(LeasePayload.METHOD_THREE_STOP, LeasePayload.METHOD_ONE_STOP)

    fun deny(reason: DenyReason): String = when (reason) {
        DenyReason.NO_LEASE -> "Sin licencia activa en este control. Conéctate a internet con el control encendido."
        DenyReason.METHOD_NOT_IN_PACKAGE -> "Tu paquete no incluye este método de inspección."
        DenyReason.RC_NOT_CONNECTED -> "Conecta el control remoto para continuar."
        DenyReason.WRONG_RC -> "Este control no es el registrado en la licencia."
        DenyReason.NEEDS_SYNC -> "Conéctate a internet para empezar una turbina nueva."
        DenyReason.NO_PERMITS -> "Sin turbinas disponibles en este control. Conéctate a internet para recargar."
        DenyReason.INVALID_EVENT -> "No se pudo registrar la turbina. Intenta de nuevo."
    }

    fun refusal(code: String): String = when (code) {
        "license_inactive" -> "La licencia del proyecto está suspendida o terminada."
        "controller_revoked" -> "Este control fue dado de baja de la licencia."
        "controller_limit" -> "Se alcanzó el número de controles de la licencia."
        "license_missing" -> "El proyecto no tiene licencia."
        else -> "No se pudo validar la licencia."
    }

    fun status(v: LicenseView, offline: Boolean): String {
        val base = "Licencia: ${v.machinesConfirmed}/${v.machinesTotal} máquinas · ${v.freePermits} turbinas disponibles en este control"
        return if (offline) "$base · sin conexión" else base
    }

    /**
     * La línea de estado según `Licensing.status`: con lote, los números; sin lote (`null` o `packageCode == ""`),
     * el último rechazo o, si no hay, que falta licencia en este control.
     */
    fun statusLine(v: LicenseView?, offline: Boolean): String = when {
        v != null && v.packageCode.isNotEmpty() -> status(v, offline)
        v?.lastRefusal != null -> refusal(v.lastRefusal)
        else -> deny(DenyReason.NO_LEASE)
    }

    /**
     * Métodos que el paquete deja elegir. Sin lote (`null` o `""`) no se restringe: la revisión antes de despegar
     * es la que niega. Un paquete desconocido no permite ninguno (igual que [LeasePayload.allows]).
     */
    fun allowedMethods(packageCode: String?): Set<String> {
        if (packageCode.isNullOrEmpty()) return ALL_METHODS
        return ALL_METHODS.filterTo(LinkedHashSet()) { allows(packageCode, it) }
    }

    private fun allows(packageCode: String, method: String): Boolean = when (packageCode) {
        "b_integral" -> method == LeasePayload.METHOD_THREE_STOP || method == LeasePayload.METHOD_ONE_STOP
        "a_three_stop" -> method == LeasePayload.METHOD_THREE_STOP
        "a_one_stop" -> method == LeasePayload.METHOD_ONE_STOP
        else -> false
    }

    /** `id` de la turbina [turbineName] en el caché `cache_master_turbines_<pid>` (elementos `{id, name}`); `null` si no está. */
    fun assetIdFor(masterTurbinesJson: String?, turbineName: String): String? = try {
        val arr = JSONArray(masterTurbinesJson ?: return null)
        (0 until arr.length())
            .mapNotNull { arr.optJSONObject(it) }
            .firstOrNull { it.optString("name") == turbineName }
            ?.let { if (it.isNull("id")) null else it.optString("id").ifEmpty { null } }
    } catch (e: org.json.JSONException) {
        null
    }
}
