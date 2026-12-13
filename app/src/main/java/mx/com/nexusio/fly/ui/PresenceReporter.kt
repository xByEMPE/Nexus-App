package mx.com.nexusio.fly.ui

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import mx.com.nexusio.fly.BuildConfig
import java.io.IOException

/**
 * Reporta al servidor que la cuenta usa la app (versión y dispositivo), también en un teléfono sin control. Como mucho
 * una vez cada 15 minutos por cuenta. Nunca falla hacia afuera: sin red se reintenta en la siguiente llamada; si el
 * servidor responde con error (p. ej. 404 de un servidor sin la RPC) cuenta como intento y se espera el plazo.
 */
class PresenceReporter(private val store: Store, private val clock: () -> Long = System::currentTimeMillis) {

    /** Hora (ms) del último intento por cuenta. */
    interface Store {
        fun lastReportAt(email: String): Long
        fun setLastReportAt(email: String, millis: Long)
    }

    /**
     * Llama a [send] si ya pasó el plazo para [email] (sin espacios ni mayúsculas: la misma cuenta escrita distinto
     * comparte el plazo). Si el último intento quedó en el futuro (el reloj del teléfono se atrasó), se reporta ya.
     * Bloqueante: [send] hace la petición de red.
     */
    @Synchronized
    fun reportIfDue(email: String, send: () -> Unit) {
        val account = email.trim().lowercase()
        val now = clock()
        val last = store.lastReportAt(account)
        if (last != 0L && now >= last && now - last < INTERVAL_MS) return
        try {
            send()
            store.setLastReportAt(account, now)
        } catch (e: IOException) {
            // Sin red: no cuenta, se reintenta en la siguiente llamada.
        } catch (e: Exception) {
            // El servidor respondió con error (AppApiException) u otro fallo: cuenta como intento.
            store.setLastReportAt(account, now)
        }
    }

    companion object {
        const val INTERVAL_MS = 15 * 60_000L
        private const val KEY_PREFIX = "presence_last_at_"

        /** «Fabricante Modelo», sin repetir el fabricante si el modelo ya empieza con él. */
        fun deviceName(manufacturer: String, model: String): String {
            val maker = manufacturer.trim()
            val name = model.trim()
            return if (maker.isEmpty() || name.startsWith(maker, ignoreCase = true)) name else "$maker $name"
        }

        private var instance: PresenceReporter? = null

        private fun get(context: Context): PresenceReporter = synchronized(this) {
            instance ?: run {
                val prefs = context.applicationContext.getSharedPreferences(SessionManager.PREFS, Context.MODE_PRIVATE)
                PresenceReporter(object : Store {
                    override fun lastReportAt(email: String) = prefs.getLong(KEY_PREFIX + email, 0L)
                    override fun setLastReportAt(email: String, millis: Long) {
                        prefs.edit().putLong(KEY_PREFIX + email, millis).apply()
                    }
                }).also { instance = it }
            }
        }

        /** Reporta en segundo plano si hay sesión. Se llama al iniciar sesión y al volver a la pantalla principal. */
        fun report(context: Context) {
            val app = context.applicationContext
            val email = SessionManager.email(app)
            if (email.isEmpty() || !SessionManager.hasSession(app)) return
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    get(app).reportIfDue(email) {
                        val url = BackendConfig.SUPABASE_URL
                        val key = BackendConfig.SUPABASE_ANON_KEY
                        // Sin token vigente no se reporta; lanzar IOException deja el intento para la siguiente vez.
                        val token = (SessionManager.freshToken(app, url, key) as? SessionManager.Token.Valid)?.value
                            ?: throw IOException("sin sesión vigente")
                        AppApi.reportPresence(
                            url, key, token, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME,
                            deviceName(Build.MANUFACTURER ?: "", Build.MODEL ?: ""),
                        )
                    }
                } catch (e: Exception) {
                    // La presencia es opcional: nunca interrumpe la app.
                }
            }
        }
    }
}
