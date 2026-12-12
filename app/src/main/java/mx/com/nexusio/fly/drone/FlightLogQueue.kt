package mx.com.nexusio.fly.drone

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Cola local (offline-first) de tiempo de vuelo por enviar al servidor. Puro: el almacenamiento se inyecta.
 * Las instancias comparten un candado para que el escucha del dron y la subida no se pisen.
 */
class FlightLogQueue(private val storage: KeyValue) {
    interface KeyValue {
        fun get(): String?
        fun put(v: String)
    }

    /** Devuelve el id nuevo, o "" si el registro no es válido (menos de 1 s o fuente desconocida); más de 24 h se recorta a 24 h. */
    fun add(seconds: Int, startedAtIso: String, source: String, projectId: String?, assetId: String?, aircraftSerial: String?): String {
        if (seconds < 1 || source !in SOURCES) return ""
        val id = UUID.randomUUID().toString()
        val entry = JSONObject()
            .put("id", id)
            .put("seconds", minOf(seconds, MAX_SECONDS))
            .put("started_at", startedAtIso)
            .put("source", source)
        projectId?.let { entry.put("project_id", it) }
        assetId?.let { entry.put("asset_id", it) }
        aircraftSerial?.let { entry.put("aircraft_serial", it) }
        synchronized(LOCK) {
            val all = load()
            all.put(entry)
            storage.put(all.toString())
        }
        return id
    }

    /** Los 200 más antiguos (tope del servidor por llamada). */
    fun pending(): JSONArray = synchronized(LOCK) {
        val all = load()
        val out = JSONArray()
        for (i in 0 until minOf(all.length(), MAX_BATCH)) out.put(all.getJSONObject(i))
        out
    }

    fun ack(ids: Set<String>) {
        if (ids.isEmpty()) return
        synchronized(LOCK) {
            val all = load()
            val kept = JSONArray()
            for (i in 0 until all.length()) {
                val e = all.getJSONObject(i)
                if (e.optString("id") !in ids) kept.put(e)
            }
            storage.put(kept.toString())
        }
    }

    /** Segundos de todo lo pendiente (no solo del lote de 200). */
    fun pendingSeconds(): Int = synchronized(LOCK) {
        val all = load()
        var sum = 0L
        for (i in 0 until all.length()) sum += all.getJSONObject(i).optInt("seconds", 0)
        minOf(sum, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun load(): JSONArray = try {
        JSONArray(storage.get() ?: "[]")
    } catch (e: Exception) {
        JSONArray()
    }

    companion object {
        const val MAX_BATCH = 200
        const val MAX_SECONDS = 86400
        private val SOURCES = setOf("app", "manual")
        private val LOCK = Any()
    }
}
