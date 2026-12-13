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
        LEASE_UNVERIFIED -> "No se pudo verificar la licencia. Actualiza la app o avisa a soporte."
        else -> "No se pudo validar la licencia."
    }

    fun status(v: LicenseView, offline: Boolean): String {
        val base = "Licencia: ${v.machinesConfirmed}/${v.machinesTotal} máquinas · ${v.freePermits} turbinas disponibles en este control"
        return if (offline) "$base · sin conexión" else base
    }

    /**
     * La línea de estado según `Licensing.status`: con lote, los números; sin lote (`null` o `packageCode == ""`),
     * el último rechazo; si no hay y la última sincronización terminó en `FAILED` ([failed]), que no se pudo validar;
     * si no, que falta licencia en este control.
     */
    fun statusLine(v: LicenseView?, offline: Boolean, failed: Boolean = false): String = when {
        v != null && v.packageCode.isNotEmpty() -> status(v, offline)
        v?.lastRefusal != null -> refusal(v.lastRefusal)
        // La última sincronización falló (sesión, servidor): no es falta de red, no se pide "conéctate".
        failed -> refusal("")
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

    /**
     * Paquete que limita el modo: el del lote si lo hay (manda), y si no ([leasePackage] `null` o `""`, como en un
     * teléfono sin control) el `license.package` que trae la lista de proyectos ([projectPackage]).
     */
    fun effectivePackage(leasePackage: String?, projectPackage: String?): String? =
        leasePackage?.takeIf { it.isNotEmpty() } ?: projectPackage

    /** Texto al tocar el modo que el paquete no incluye; `null` si el paquete los incluye todos o no hay paquete. */
    fun unavailableModeMessage(packageCode: String): String? = when (packageCode) {
        "a_three_stop" -> "Este modo no está disponible con la suscripción del proyecto (Three Stop)."
        "a_one_stop" -> "Este modo no está disponible con la suscripción del proyecto (One Stop)."
        else -> null
    }

    private fun allows(packageCode: String, method: String): Boolean = when (packageCode) {
        "b_integral" -> method == LeasePayload.METHOD_THREE_STOP || method == LeasePayload.METHOD_ONE_STOP
        "a_three_stop" -> method == LeasePayload.METHOD_THREE_STOP
        "a_one_stop" -> method == LeasePayload.METHOD_ONE_STOP
        else -> false
    }

    /**
     * `asset_id` de la turbina elegida, comprobado contra el caché `cache_master_turbines_<pid>` (elementos
     * `{id, name}`) del proyecto de la licencia. Un parque puede repetir nombres, así que manda el id de la fila
     * elegida ([selectedAssetId]): sirve solo si está en el caché de este proyecto (una turbina elegida en otro
     * proyecto da `null`). Sin id (preferencias de una versión anterior) se busca por [turbineName], pero solo si
     * el nombre es único; repetido o ausente da `null` y el piloto la vuelve a elegir.
     */
    fun assetIdForSelection(masterTurbinesJson: String?, selectedAssetId: String?, turbineName: String): String? = try {
        val rows = JSONArray(masterTurbinesJson ?: return null).let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        }
        fun idOf(o: org.json.JSONObject) = if (o.isNull("id")) null else o.optString("id").ifEmpty { null }
        if (!selectedAssetId.isNullOrEmpty()) {
            selectedAssetId.takeIf { id -> rows.any { idOf(it) == id } }
        } else {
            rows.filter { it.optString("name") == turbineName }.singleOrNull()?.let(::idOf)
        }
    } catch (e: org.json.JSONException) {
        null
    }
}
