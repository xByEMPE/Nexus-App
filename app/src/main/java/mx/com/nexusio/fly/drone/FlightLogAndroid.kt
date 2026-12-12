package mx.com.nexusio.fly.drone

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.v5.manager.KeyManager
import mx.com.nexusio.fly.license.DjiSerials
import mx.com.nexusio.fly.ui.AppApi
import mx.com.nexusio.fly.ui.BackendConfig
import mx.com.nexusio.fly.ui.SessionManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

private const val PREFS = "Nexus_Safety_Prefs"
private const val QUEUE_KEY = "flight_log_queue"
private const val TAG = "FlightLog"

/** La cola de tiempo de vuelo guardada en `Nexus_Safety_Prefs`. */
object FlightLog {
    fun queue(ctx: Context): FlightLogQueue = FlightLogQueue(PrefsKeyValue(ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)))

    /** Piloto con sesión (correo en minúsculas); vacío si nadie la tiene. */
    fun owner(ctx: Context): String = SessionManager.email(ctx).trim().lowercase(Locale.ROOT)

    fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    private class PrefsKeyValue(private val prefs: SharedPreferences) : FlightLogQueue.KeyValue {
        override fun get(): String? = prefs.getString(QUEUE_KEY, null)
        override fun put(v: String) { prefs.edit().putString(QUEUE_KEY, v).apply() }
    }
}

/** Alimenta un [FlightTimer] con `KeyIsFlying` y encola cada tramo cerrado (source = "app"). Dueño de escucha propio: no choca con otros escuchas de la pantalla. */
class FlightLogRecorder(private val ctx: Context, private val projectId: String?, private val assetId: String?) {
    private val queue = FlightLog.queue(ctx)
    private val timer = FlightTimer { System.currentTimeMillis() }
    private val owner = Any()
    private var serial: String? = null

    fun start() {
        try {
            KeyManager.getInstance().listen(KeyTools.createKey(FlightControllerKey.KeyIsFlying), owner) { _, flying ->
                if (flying == null) return@listen
                synchronized(timer) {
                    if (flying) serial = DjiSerials.aircraftSerial() ?: serial
                    timer.onFlying(flying)?.let { enqueue(it) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo escuchar KeyIsFlying", e)
        }
    }

    /** En `onDestroy`: deja de escuchar y cierra el tramo si la pantalla se cerró en el aire. */
    fun stop() {
        try { KeyManager.getInstance().cancelListen(owner) } catch (_: Exception) { }
        synchronized(timer) { timer.close()?.let { enqueue(it) } }
    }

    private fun enqueue(seg: FlightSegment) {
        queue.add(FlightLog.owner(ctx), seg.seconds, FlightLog.iso(seg.startedAtMs), "app", projectId, assetId, DjiSerials.aircraftSerial() ?: serial)
    }
}

/** Sube la cola al servidor sin bloquear la pantalla. Sin red o sin sesión válida no hace nada. */
object FlightLogUploader {
    private val running = AtomicBoolean(false)
    private val migrationLock = Any()

    /**
     * Migración única: las horas manuales que quedaron en el pref viejo `pending_flight_hours` pasan a la cola como
     * entrada "manual" y el pref queda en 0. Se llama antes de subir (aquí) y al abrir el perfil del piloto.
     */
    fun migrateLegacyHours(ctx: Context) {
        synchronized(migrationLock) {
            val prefs = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val owner = FlightLog.owner(ctx)
            if (owner.isEmpty()) return // se migra cuando haya un piloto con sesión: se le atribuye a él
            val hours = prefs.getFloat("pending_flight_hours", 0f).toDouble()
            if (hours <= 0.0) return
            val seconds = (hours * 3600).roundToInt()
            if (seconds >= 1) FlightLog.queue(ctx).add(owner, seconds, FlightLog.iso(System.currentTimeMillis()), "manual", null, null, null)
            prefs.edit().putFloat("pending_flight_hours", 0f).apply()
        }
    }

    /** [onDone] corre en el hilo de fondo tras una subida que terminó sin error de red. */
    fun upload(ctx: Context, onDone: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return
        Thread {
            try {
                migrateLegacyHours(app)
                val queue = FlightLog.queue(app)
                val owner = FlightLog.owner(app)
                if (owner.isEmpty() || queue.pending(owner).length() == 0) return@Thread
                val token = (SessionManager.freshToken(app, BackendConfig.SUPABASE_URL, BackendConfig.SUPABASE_ANON_KEY) as? SessionManager.Token.Valid)?.value
                    ?: return@Thread
                val seconds = FlightLogSync.run(
                    queue,
                    owner,
                    { AppApi.logFlight(BackendConfig.SUPABASE_URL, BackendConfig.SUPABASE_ANON_KEY, token, it) },
                    { Log.w(TAG, "Registro de vuelo descartado por el servidor (400): $it") },
                )
                if (seconds != null) {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat("pilot_hours", (seconds / 3600.0).toFloat()).apply()
                }
                onDone?.invoke()
            } catch (e: Exception) {
                // Sin red o error del servidor: la cola se conserva y se reintenta en la próxima apertura.
            } finally {
                running.set(false)
            }
        }.start()
    }
}
