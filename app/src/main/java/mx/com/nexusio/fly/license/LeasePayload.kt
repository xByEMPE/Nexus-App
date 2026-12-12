package mx.com.nexusio.fly.license

import org.json.JSONArray
import org.json.JSONObject

/** Contenido verificado de un lote (`payload` de la Edge Function `license-lease`). */
data class LeasePayload(
    val leaseId: String,
    val licenseId: String,
    val projectId: String,
    val packageCode: String,
    val rcSerial: String,
    val installId: String,
    val permits: Int,
    val machinesTotal: Int,
    val machinesHeld: Int,
    val machinesConfirmed: Int,
    val available: Int,
    /** asset_id → estado del uso en el servidor (`reserved`, `completed`, `confirmed`). */
    val held: Map<String, String>,
    val issuedAt: String,
) {

    /** Paquetes: `a_three_stop` → solo `three_stop`; `a_one_stop` → solo `one_stop`; `b_integral` → los dos. */
    fun allows(method: String): Boolean = when (packageCode) {
        "b_integral" -> method == METHOD_THREE_STOP || method == METHOD_ONE_STOP
        "a_three_stop" -> method == METHOD_THREE_STOP
        "a_one_stop" -> method == METHOD_ONE_STOP
        else -> false
    }

    companion object {
        const val METHOD_THREE_STOP = "three_stop"
        const val METHOD_ONE_STOP = "one_stop"

        /** `null` si no es un objeto JSON, si falta un campo o si su tipo está mal. Nunca lanza. */
        fun parse(json: String): LeasePayload? = try {
            parseObject(JSONObject(json))
        } catch (e: Exception) {
            null
        }

        private fun parseObject(o: JSONObject): LeasePayload? {
            val heldArr = o.opt("held") as? JSONArray ?: return null
            val held = LinkedHashMap<String, String>()
            for (i in 0 until heldArr.length()) {
                val h = heldArr.opt(i) as? JSONObject ?: return null
                val asset = str(h, "asset_id") ?: return null
                val state = str(h, "state") ?: return null
                held[asset] = state
            }
            return LeasePayload(
                leaseId = str(o, "lease_id") ?: return null,
                licenseId = str(o, "license_id") ?: return null,
                projectId = str(o, "project_id") ?: return null,
                packageCode = str(o, "package") ?: return null,
                rcSerial = str(o, "rc_serial") ?: return null,
                installId = str(o, "install_id") ?: return null,
                permits = count(o, "permits") ?: return null,
                machinesTotal = count(o, "machines_total") ?: return null,
                machinesHeld = count(o, "machines_held") ?: return null,
                machinesConfirmed = count(o, "machines_confirmed") ?: return null,
                available = count(o, "available") ?: return null,
                held = held,
                issuedAt = str(o, "issued_at") ?: return null,
            )
        }

        private fun str(o: JSONObject, k: String): String? = (o.opt(k) as? String)?.takeIf { it.isNotEmpty() }

        /** Entero ≥ 0. org.json entrega Integer o Long según el tamaño; un decimal o un texto no vale. */
        private fun count(o: JSONObject, k: String): Int? {
            val n = when (val v = o.opt(k)) {
                is Int -> v.toLong()
                is Long -> v
                else -> return null
            }
            return if (n in 0..Int.MAX_VALUE) n.toInt() else null
        }
    }
}
