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
    /** Instante ISO-8601 con zona (siempre interpretable: [parse] rechaza el lote si no lo es). */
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
                issuedAt = str(o, "issued_at")?.takeIf { IsoTime.parseMicros(it) != null } ?: return null,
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

/**
 * Instantes ISO-8601 con zona, como los escribe Postgres en JSON (`2026-12-12T12:00:00.123456+00:00`) o la app
 * (`...Z`). Escrito a mano porque `java.time` pide API 26 y la app soporta 24.
 */
internal object IsoTime {
    private val RE = Regex(
        """(\d{4})-(\d{2})-(\d{2})[Tt ](\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?(?:([Zz])|([+-])(\d{2})(?::?(\d{2}))?)"""
    )

    /** Microsegundos desde 1970-01-01T00:00Z, o `null` si el texto no es un instante válido. Nunca lanza. */
    fun parseMicros(s: String): Long? {
        val m = RE.matchEntire(s) ?: return null
        val g = m.groupValues
        val y = g[1].toInt()
        val mo = g[2].toInt()
        val d = g[3].toInt()
        val h = g[4].toInt()
        val mi = g[5].toInt()
        val se = g[6].toInt()
        if (mo !in 1..12 || d !in 1..daysInMonth(y, mo) || h > 23 || mi > 59 || se > 59) return null
        val micros = g[7].padEnd(6, '0').take(6).toLong()
        val offsetSec = if (g[8].isNotEmpty()) 0 else {
            val oh = g[10].toInt()
            val om = g[11].ifEmpty { "0" }.toInt()
            if (oh > 18 || om > 59) return null
            (oh * 3600 + om * 60) * (if (g[9] == "-") -1 else 1)
        }
        val secs = daysFromCivil(y, mo, d) * 86_400L + h * 3600 + mi * 60 + se - offsetSec
        return secs * 1_000_000L + micros
    }

    private fun isLeap(y: Int) = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0

    private fun daysInMonth(y: Int, m: Int) = when (m) {
        2 -> if (isLeap(y)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** Días desde 1970-01-01 (algoritmo `days_from_civil` de H. Hinnant). */
    private fun daysFromCivil(year: Int, m: Int, d: Int): Long {
        val y = (if (m <= 2) year - 1 else year).toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }
}
