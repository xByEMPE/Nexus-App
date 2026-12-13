package mx.com.nexusio.fly.ui

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** El servidor respondió con un código que no es 2xx. Las pantallas lo traducen a un mensaje en español. */
class AppApiException(val status: Int) : Exception("HTTP $status")

/**
 * RPCs de Nexus para la app del piloto. Todas son bloqueantes: llamar fuera del hilo principal.
 * Sin red lanzan [IOException]; con respuesta no 2xx lanzan [AppApiException].
 */
object AppApi {
    fun flightProjects(url: String, anonKey: String, token: String): JSONArray =
        JSONArray(rpc(url, anonKey, token, "app_flight_projects", JSONObject()))

    fun projectTurbines(url: String, anonKey: String, token: String, projectId: String): JSONObject =
        JSONObject(rpc(url, anonKey, token, "app_project_turbines", JSONObject().put("p_project", projectId)))

    fun projectWtgm(url: String, anonKey: String, token: String, projectId: String): JSONArray =
        JSONArray(rpc(url, anonKey, token, "app_project_wtgm", JSONObject().put("p_project", projectId)))

    /** El documento `.wtgm` de la turbina, como texto JSON. */
    fun turbineWtgm(url: String, anonKey: String, token: String, assetId: String): String =
        rpc(url, anonKey, token, "app_turbine_wtgm", JSONObject().put("p_asset", assetId))

    fun myPilotProfile(url: String, anonKey: String, token: String): JSONObject =
        JSONObject(rpc(url, anonKey, token, "app_my_pilot_profile", JSONObject()))

    fun logFlight(url: String, anonKey: String, token: String, entries: JSONArray): JSONObject =
        JSONObject(rpc(url, anonKey, token, "app_log_flight", JSONObject().put("p_entries", entries)))

    /**
     * Avisa al servidor que esta cuenta usa la app (versión y dispositivo), para la página «Personal» del cliente.
     * Un servidor sin `app_report_presence` responde 404 ([AppApiException]).
     */
    fun reportPresence(url: String, anonKey: String, token: String, versionCode: Int, versionName: String, device: String) {
        rpc(url, anonKey, token, "app_report_presence", presenceBody(versionCode, versionName, device))
    }

    /** El servidor rechaza nombres de versión de más de 40 caracteres y dispositivos de más de 80: se recortan antes. */
    fun presenceBody(versionCode: Int, versionName: String, device: String): JSONObject = JSONObject()
        .put("p_version_code", versionCode)
        .put("p_version_name", versionName.take(40))
        .put("p_device_model", device.take(80))

    /** Un caché viejo sin el campo da `false`. */
    fun isClientPilot(project: JSONObject): Boolean = project.optBoolean("is_client_pilot", false)

    /**
     * `license.package` del proyecto según `app_flight_projects`, para limitar el modo aunque no haya lote (teléfono
     * sin control). `null` sin licencia, con licencia `finished` o desde un servidor viejo sin el campo: no se limita.
     */
    fun licensePackage(project: JSONObject): String? {
        val license = project.optJSONObject("license") ?: return null
        if (license.optString("status") == "finished" || license.isNull("package")) return null
        return license.optString("package").ifEmpty { null }
    }

    /**
     * ¿El caché de proyectos dice qué proyectos son de piloto cliente? Uno guardado por la app 3.0 no trae
     * `is_client_pilot`: leerlo daría `false` (técnico, sin licencia) en proyectos que sí la piden, así que no se usa.
     */
    fun cacheHasRoleInfo(arr: JSONArray): Boolean =
        (0 until arr.length()).all { arr.optJSONObject(it)?.has("is_client_pilot") == true }

    /** (turbinas, inspecciones) con la forma que guardan `cache_master_turbines_<pid>` y la mezcla de inspeccionadas. */
    fun turbinesFromRpc(json: JSONObject): Pair<JSONArray, JSONArray> =
        (json.optJSONArray("turbines") ?: JSONArray()) to (json.optJSONArray("inspections") ?: JSONArray())

    private fun rpc(url: String, anonKey: String, token: String, name: String, body: JSONObject): String {
        val connection = URL("$url/rest/v1/rpc/$name").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("apikey", anonKey)
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) throw AppApiException(code)
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
