package mx.com.nexusio.fly.license

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Respuesta de la Edge Function `license-lease`. */
sealed interface SyncResult {
    /** 200: reporte aplicado y lote firmado. */
    data class Ok(val lease: SignedLease) : SyncResult

    /** 409 con `report`: el reporte SÍ se aplicó, pero no hay lote (`license_inactive`, `controller_limit`, ...). */
    data class Refused(val code: String) : SyncResult

    /** Cualquier otro error: no se aplicó nada. [code] es el `error` del servidor o `internal_error` si no se entiende. */
    data class Failed(val code: String, val status: Int) : SyncResult

    /** Sin red (o sin sesión renovable por falta de red). */
    object Offline : SyncResult {
        override fun toString() = "Offline"
    }
}

object LicenseClient {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000

    /** Interpreta la respuesta. Pura; nunca lanza. */
    fun parse(status: Int, body: String): SyncResult {
        val o = try {
            JSONObject(body)
        } catch (e: Exception) {
            return SyncResult.Failed("internal_error", status)
        }
        val error = (o.opt("error") as? String)?.takeIf { it.isNotEmpty() }
        if (status in 200..299) {
            val lease = SignedLease.fromJson(o.opt("lease") as? JSONObject)
            return if (lease != null) SyncResult.Ok(lease) else SyncResult.Failed("lease_missing", status)
        }
        // La Edge Function manda `report: appliedReport ?? null`: la clave existe aunque el valor sea null.
        if (status == 409 && o.has("report")) return SyncResult.Refused(error ?: "internal_error")
        return SyncResult.Failed(error ?: "internal_error", status)
    }

    /** POST bloqueante a [url] (la URL completa de la función). Una `IOException` da [SyncResult.Offline]. */
    fun post(url: String, anonKey: String, token: String, body: JSONObject): SyncResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("apikey", anonKey)
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            parse(status, text)
        } catch (e: IOException) {
            SyncResult.Offline
        } finally {
            conn?.disconnect()
        }
    }
}
