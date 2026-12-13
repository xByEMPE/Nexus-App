package mx.com.nexusio.fly.drone.onestop.job

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mx.com.nexusio.fly.ui.AppApi
import mx.com.nexusio.fly.ui.AppApiException
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/** Una fila de la tabla `wtgmFile` de Supabase: los datos para elegirla, sin el `.wtgm` completo. */
data class RemoteWtgm(
    val id: String,
    val windFarm: String,
    val manufacturer: String,
    val model: String,
    val towerHeightM: Double?,
    val rotorDiameterM: Double?,
    val bladeLengthM: Double?,
    val createdAt: String?,
) {
    /** "2026-10-25T17:18:33+00:00" → "25/10/2026" (vacío si no hay fecha legible). */
    val createdDay: String
        get() = createdAt?.take(10)?.split("-")?.takeIf { it.size == 3 }?.let { "${it[2]}/${it[1]}/${it[0]}" }.orEmpty()
}

class RemoteWtgmException(message: String) : Exception(message)

object RemoteWtgmParser {
    fun parseList(json: String): List<RemoteWtgm> {
        val array = try { JSONArray(json) } catch (e: Exception) { throw RemoteWtgmException("Respuesta inválida del servidor") }
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            if (id.isEmpty()) return@mapNotNull null
            RemoteWtgm(
                id = id,
                windFarm = o.optString("wind_farm").takeUnless { o.isNull("wind_farm") }.orEmpty(),
                manufacturer = o.optString("manufacturer").takeUnless { o.isNull("manufacturer") }.orEmpty(),
                model = o.optString("wtg_model").takeUnless { o.isNull("wtg_model") }.orEmpty(),
                towerHeightM = o.number("tower_height_m"),
                rotorDiameterM = o.number("rotor_diameter_m"),
                bladeLengthM = o.number("blade_length_m"),
                createdAt = o.optString("created_at").takeUnless { o.isNull("created_at") || it.isEmpty() },
            )
        }
    }

    /** Primero los del parque del proyecto, luego el resto; dentro de cada grupo los más recientes arriba. */
    fun sorted(list: List<RemoteWtgm>, windFarm: String?): List<RemoteWtgm> {
        val wanted = windFarm?.let(::normalize).orEmpty()
        return list.sortedWith(
            compareByDescending<RemoteWtgm> { wanted.isNotEmpty() && sameFarm(it.windFarm, windFarm) }
                .thenByDescending { it.createdAt.orEmpty() }
                .thenBy { normalize(it.windFarm) }
        )
    }

    /**
     * Una fila por modelo de máquina: agrupa las que comparten parque, fabricante, modelo y dimensiones.
     * Conserva el orden de la lista recibida y devuelve el primer elemento de cada grupo con su conteo.
     */
    fun grouped(rows: List<RemoteWtgm>): List<Pair<RemoteWtgm, Int>> =
        rows.groupBy { listOf(it.windFarm, it.manufacturer, it.model, it.towerHeightM, it.rotorDiameterM, it.bladeLengthM) }
            .values.map { it.first() to it.size }

    fun sameFarm(a: String?, b: String?): Boolean {
        val x = a?.let(::normalize).orEmpty()
        return x.isNotEmpty() && x == b?.let(::normalize).orEmpty()
    }

    private fun normalize(s: String) =
        Normalizer.normalize(s.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").replace(Regex("\\s+"), " ")

    private fun JSONObject.number(key: String): Double? = if (isNull(key) || !has(key)) null else optDouble(key).takeUnless { it.isNaN() }
}

/** Lee los jobs de los aerogeneradores del proyecto con la sesión del piloto (RPCs `app_project_wtgm` y `app_turbine_wtgm`). */
class WtgmRemoteSource(
    private val supabaseUrl: String,
    private val anonKey: String,
    private val projectId: () -> String?,
    private val token: () -> String,
) {
    /** Sin proyecto seleccionado no hay nada que listar. */
    suspend fun list(): List<RemoteWtgm> = withContext(Dispatchers.IO) {
        val project = projectId()?.takeIf { it.isNotEmpty() } ?: return@withContext emptyList()
        call { RemoteWtgmParser.parseList(AppApi.projectWtgm(supabaseUrl, anonKey, authToken(), project).toString()) }
    }

    /** El `.wtgm` completo de una turbina (`id` es el de la fila de la lista), como texto JSON. */
    suspend fun download(id: String): String = withContext(Dispatchers.IO) {
        call { AppApi.turbineWtgm(supabaseUrl, anonKey, authToken(), id) }
    }

    private fun authToken() = token().ifEmpty { anonKey }

    private fun <T> call(block: () -> T): T = try {
        block()
    } catch (e: AppApiException) {
        throw RemoteWtgmException(
            when (e.status) {
                401, 403 -> "Sesión vencida o sin permiso. Vuelve a iniciar sesión"
                else -> "Error del servidor (${e.status})"
            }
        )
    } catch (e: java.io.IOException) {
        throw RemoteWtgmException("Sin conexión con el servidor")
    } catch (e: org.json.JSONException) {
        throw RemoteWtgmException("Respuesta inválida del servidor")
    }
}
