package mx.com.nexusio.fly.license

import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** Respuesta de la Edge Function `license-lease`. */
sealed interface SyncResult {
    /** 200: reporte aplicado y lote firmado. */
    data class Ok(val lease: SignedLease) : SyncResult

    /** 409 con `report`: el reporte SÍ se aplicó, pero no hay lote (`license_inactive`, `controller_limit`, ...). */
    data class Refused(val code: String) : SyncResult

    /** Cualquier otro error: no se aplicó nada. [code] es el `error` del servidor o `internal_error` si no se entiende. */
    data class Failed(val code: String, val status: Int) : SyncResult

    /**
     * Se cortó la red con la petición ya en camino (o pudo estarlo): el servidor quizá aplicó el reporte, así que
     * el lote se queda marcado como reportado.
     */
    object Offline : SyncResult {
        override fun toString() = "Offline"
    }

    /**
     * Sin red y la petición seguro no salió (falló antes de escribir el cuerpo: DNS, conexión, TLS, o no había
     * sesión renovable). El servidor no vio el reporte: el lote puede seguir gastándose.
     */
    object NotSent : SyncResult {
        override fun toString() = "NotSent"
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

    /**
     * ¿La petición seguro no llegó al servidor? Solo si falló al conectar ([bodyStarted] `false`: DNS, conexión
     * rechazada, sin ruta, tiempo de conexión agotado, TLS). Cualquier falla con el cuerpo ya en camino, o de otro
     * tipo, cuenta como "quizá aplicado". Pura.
     */
    internal fun isNotSent(e: IOException, bodyStarted: Boolean): Boolean =
        !bodyStarted && (
            e is UnknownHostException || e is ConnectException || e is NoRouteToHostException ||
                e is SocketTimeoutException || e is SSLHandshakeException
            )

    /**
     * POST bloqueante a [url] (la URL completa de la función). Una `IOException` al conectar da
     * [SyncResult.NotSent]; con el cuerpo ya en camino, [SyncResult.Offline] (ver [isNotSent]).
     */
    fun post(url: String, anonKey: String, token: String, body: JSONObject): SyncResult {
        var conn: HttpURLConnection? = null
        var bodyStarted = false
        return try {
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("apikey", anonKey)
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            // Largo fijo: el cuerpo se transmite al escribirlo (no en un búfer que salga hasta `responseCode`),
            // así que pedir el flujo es la fase de conexión (DNS, TCP, TLS) y lo que falle ahí no salió.
            conn.setFixedLengthStreamingMode(bytes.size)
            val out = conn.outputStream
            bodyStarted = true
            out.use { it.write(bytes) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            parse(status, text)
        } catch (e: IOException) {
            if (isNotSent(e, bodyStarted)) SyncResult.NotSent else SyncResult.Offline
        } finally {
            conn?.disconnect()
        }
    }
}
