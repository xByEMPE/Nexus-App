package mx.com.nexusio.fly.drone

import mx.com.nexusio.fly.ui.AppApiException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sube la cola con la regla de reintento. Puro: el envío se inyecta.
 * Un 400 (flight_log_invalid) por una sola entrada mala bloquearía la cola para siempre, así que ante un 400 del lote
 * se reintenta una por una: las aceptadas se confirman. Una que da 400 por sí sola y trae referencias (`project_id`,
 * `asset_id`, `aircraft_serial`: un proyecto o turbina que el servidor ya no acepta) se reintenta UNA vez sin ellas,
 * con el mismo `id` (idempotente): el tiempo de vuelo cuenta aunque se pierda la referencia. Si aun así da 400 se
 * descarta (se avisa en [onDropped]).
 * [IOException][java.io.IOException] y otros errores se propagan sin tocar la cola.
 * Devuelve los segundos totales del servidor (`flight_seconds`) de la última respuesta, o null si no se envió nada.
 */
object FlightLogSync {
    fun run(queue: FlightLogQueue, owner: String, send: (JSONArray) -> JSONObject, onDropped: (String) -> Unit): Long? {
        var serverSeconds: Long? = null
        while (true) {
            val batch = queue.pending(owner)
            if (batch.length() == 0) return serverSeconds
            try {
                serverSeconds = secondsOf(send(batch)) ?: serverSeconds
                queue.ack(ids(batch))
            } catch (e: AppApiException) {
                if (e.status != 400) throw e
                for (i in 0 until batch.length()) {
                    val entry = batch.getJSONObject(i)
                    val id = entry.getString("id")
                    try {
                        serverSeconds = secondsOf(send(JSONArray().put(entry))) ?: serverSeconds
                    } catch (single: AppApiException) {
                        if (single.status != 400) throw single
                        val bare = withoutReferences(entry)
                        if (bare == null) {
                            onDropped(id)
                        } else {
                            try {
                                serverSeconds = secondsOf(send(JSONArray().put(bare))) ?: serverSeconds
                            } catch (retry: AppApiException) {
                                if (retry.status != 400) throw retry
                                onDropped(id)
                            }
                        }
                    }
                    queue.ack(setOf(id))
                }
            }
        }
    }

    private val REFERENCES = listOf("project_id", "asset_id", "aircraft_serial")

    /** Copia de [entry] sin referencias; `null` si no traía ninguna (reintentar daría lo mismo). */
    private fun withoutReferences(entry: JSONObject): JSONObject? {
        if (REFERENCES.none { entry.has(it) }) return null
        return JSONObject(entry.toString()).apply { REFERENCES.forEach { remove(it) } }
    }

    private fun ids(batch: JSONArray): Set<String> = (0 until batch.length()).map { batch.getJSONObject(it).getString("id") }.toSet()

    private fun secondsOf(resp: JSONObject): Long? = if (resp.has("flight_seconds") && !resp.isNull("flight_seconds")) resp.optLong("flight_seconds") else null
}
