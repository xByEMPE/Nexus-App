package mx.com.nexusio.fly.drone

import mx.com.nexusio.fly.ui.NexusThemeMode
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import mx.com.nexusio.fly.ui.BackendConfig
import android.content.SharedPreferences
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import mx.com.nexusio.fly.R
import mx.com.nexusio.fly.ui.AppApi
import mx.com.nexusio.fly.ui.PresenceReporter
import mx.com.nexusio.fly.ui.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale


class PilotConfigActivity : AppCompatActivity() {

    // VISTAS LOGIN
    private lateinit var layoutLoginForm: LinearLayout
    private lateinit var etPilotEmail: EditText
    private lateinit var etPilotPassword: EditText
    private lateinit var btnPilotLogin: Button

    private val PREFS_SAFETY = "Nexus_Safety_Prefs"
    private lateinit var prefsSafety: SharedPreferences

    // URL Y KEY DE SUPABASE
    private val supabaseUrl = BackendConfig.SUPABASE_URL
    private val anonKey = BackendConfig.SUPABASE_ANON_KEY

    // VISTAS LOGIN (Se ocultarán)

    // VISTAS PERFIL PILOTO
    private lateinit var layoutPilotProfile: LinearLayout
    private lateinit var btnPilotLogout: Button
    private lateinit var tvLoggedPilotName: TextView
    private lateinit var tvLoggedPilotLicense: TextView
    private lateinit var tvCurrentFlightHours: TextView
    private lateinit var etAddFlightHours: EditText
    private lateinit var btnAddHours: Button

    // VISTAS HISTORIAL
    private lateinit var btnSyncHistory: Button
    private lateinit var lvInspectionHistory: ListView

    // VARIABLES
    private var loggedPilotHours: Double = 0.0
    private lateinit var flightQueue: FlightLogQueue

    override fun onCreate(savedInstanceState: Bundle?) {
        NexusThemeMode.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pilot_config)
        supportActionBar?.hide()

        prefsSafety = getSharedPreferences(PREFS_SAFETY, MODE_PRIVATE)
        flightQueue = FlightLog.queue(this)
        // Migración única de las horas manuales viejas (pref pending_flight_hours) a la cola, antes de pintar el perfil.
        FlightLogUploader.migrateLegacyHours(this)

        findViewById<Button>(R.id.btn_back_to_main).setOnClickListener { finish() }

        // Mapear Vistas
        layoutLoginForm = findViewById(R.id.layout_login_form)
        etPilotEmail = findViewById(R.id.et_pilot_email)
        etPilotPassword = findViewById(R.id.et_pilot_password)
        btnPilotLogin = findViewById(R.id.btn_pilot_login)

        layoutPilotProfile = findViewById(R.id.layout_pilot_profile)
        btnPilotLogout = findViewById(R.id.btn_pilot_logout)
        tvLoggedPilotName = findViewById(R.id.tv_logged_pilot_name)
        tvLoggedPilotLicense = findViewById(R.id.tv_logged_pilot_license)
        tvCurrentFlightHours = findViewById(R.id.tv_current_flight_hours)
        etAddFlightHours = findViewById(R.id.et_add_flight_hours)
        btnAddHours = findViewById(R.id.btn_add_hours)
        btnSyncHistory = findViewById(R.id.btn_sync_history)
        lvInspectionHistory = findViewById(R.id.lv_inspection_history)

        // ¡SÚPER IMPORTANTE! Esta línea activa el botón de iniciar sesión
        btnPilotLogin.setOnClickListener { realizarLoginPilotoDJI() }

        btnSyncHistory.setOnClickListener { descargarHistorialDeTurbinas() }

        configurarBotonesPerfil()
        verificarSesionPilotoLocal()
        descargarHistorialDeTurbinas(silencioso = true)
    }


    private fun verificarSesionPilotoLocal() {
        val savedEmail = prefsSafety.getString("pilot_email", "") ?: ""

        if (savedEmail.isNotEmpty()) {
            // SI HAY SESIÓN: Oculta el login y muestra el perfil
            layoutLoginForm.visibility = View.GONE
            layoutPilotProfile.visibility = View.VISIBLE

            val name = prefsSafety.getString("pilot_name", "Piloto") ?: "Piloto"
            val license = prefsSafety.getString("pilot_license", "No registrada") ?: "No registrada"
            loggedPilotHours = prefsSafety.getFloat("pilot_hours", 0f).toDouble()

            uiMostrarPerfilPiloto(name, license)

            if (SessionManager.hasSession(this) && isNetworkAvailable()) {
                // Primero se sube la cola (horas propias pendientes) y luego se baja el perfil con el total del servidor.
                FlightLogUploader.upload(this) { runOnUiThread { descargarPerfilPiloto() } }
                descargarPerfilPiloto()
            }
        } else {
            // SI NO HAY SESIÓN (Bypass de DJI): Mostramos el formulario para que inicie sesión aquí mismo
            layoutPilotProfile.visibility = View.GONE
            layoutLoginForm.visibility = View.VISIBLE
        }
    }

    private fun realizarLoginPilotoDJI() {
        val email = etPilotEmail.text.toString().trim()
        val pass = etPilotPassword.text.toString()

        if (email.isEmpty() || pass.isEmpty()) {
            mostrarToast("Llene todos los campos")
            return
        }

        btnPilotLogin.isEnabled = false
        btnPilotLogin.text = "VERIFICANDO..."

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val url = URL("$supabaseUrl/auth/v1/token?grant_type=password")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("apikey", anonKey)
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true

                val jsonInput = JSONObject().apply {
                    put("email", email)
                    put("password", pass)
                }.toString()

                conn.outputStream.use { os ->
                    val input = jsonInput.toByteArray(Charsets.UTF_8)
                    os.write(input, 0, input.size)
                }

                if (conn.responseCode == 200) {
                    val response = conn.inputStream.bufferedReader().readText()
                    val jsonResponse = JSONObject(response)
                    // Guardamos la sesión en el control DJI (con refresh token para renovarla sin volver a pedir contraseña)
                    SessionManager.saveSession(this@PilotConfigActivity, jsonResponse, email)
                    PresenceReporter.report(this@PilotConfigActivity)

                    withContext(Dispatchers.Main) {
                        btnPilotLogin.isEnabled = true
                        btnPilotLogin.text = "INICIAR SESIÓN"
                        mostrarToast("Sesión iniciada correctamente")

                        // Refrescamos la pantalla para ocultar el login y mostrar el perfil
                        verificarSesionPilotoLocal()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        btnPilotLogin.isEnabled = true
                        btnPilotLogin.text = "INICIAR SESIÓN"
                        mostrarToast("Credenciales incorrectas")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    btnPilotLogin.isEnabled = true
                    btnPilotLogin.text = "INICIAR SESIÓN"
                    mostrarToast("Error de red. Conecta el control DJI a Wi-Fi.")
                }
            }
        }
    }



    /** Nombre, licencia (solo lectura: se captura en el portal) y horas salen de app_my_pilot_profile. */
    private fun descargarPerfilPiloto() {
        if (!isNetworkAvailable()) return

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val token = (SessionManager.freshToken(this@PilotConfigActivity, supabaseUrl, anonKey) as? SessionManager.Token.Valid)?.value ?: return@launch
                val profile = AppApi.myPilotProfile(supabaseUrl, anonKey, token)

                val name = profile.optString("full_name").takeUnless { profile.isNull("full_name") || it.isEmpty() } ?: "Piloto"
                val license = profile.optString("license_number").takeUnless { profile.isNull("license_number") || it.isEmpty() } ?: "No registrada"
                loggedPilotHours = profile.optDouble("flight_seconds", 0.0) / 3600.0

                // Actualizar la caché local
                prefsSafety.edit().apply {
                    putString("pilot_name", name)
                    putString("pilot_license", license)
                    putFloat("pilot_hours", loggedPilotHours.toFloat())
                    apply()
                }

                withContext(Dispatchers.Main) {
                    uiMostrarPerfilPiloto(name, license)
                }
            } catch (e: Exception) {
                // Falla silenciosa, se mantienen los datos cacheados mostrados
            }
        }
    }

    private fun configurarBotonesPerfil() {
        btnPilotLogout.setOnClickListener {
            prefsSafety.edit().apply {
                remove("pilot_name")
                remove("pilot_license")
                remove("pilot_hours")
                apply()
            }
            SessionManager.logout(this)
            mostrarToast("Sesión cerrada")
            finish() // Regresar a la pantalla anterior
        }

        btnAddHours.setOnClickListener {
            val hoursToAdd = etAddFlightHours.text.toString().toDoubleOrNull()
            if (hoursToAdd == null || hoursToAdd <= 0.0) return@setOnClickListener

            val seconds = Math.round(hoursToAdd * 3600).toInt()
            val id = if (seconds >= 1) flightQueue.add(FlightLog.owner(this), seconds, FlightLog.iso(System.currentTimeMillis()), "manual", null, null, null) else ""
            if (id.isEmpty()) {
                mostrarToast("Captura una cantidad de horas válida.")
                return@setOnClickListener
            }

            etAddFlightHours.setText("")
            actualizarUIHoras()
            mostrarToast("Horas guardadas. Se enviarán al servidor cuando haya conexión.")
            if (isNetworkAvailable()) FlightLogUploader.upload(this) { runOnUiThread { descargarPerfilPiloto() } }
        }
    }

    private fun uiMostrarPerfilPiloto(name: String, license: String) {
        layoutPilotProfile.visibility = View.VISIBLE
        tvLoggedPilotName.text = name
        tvLoggedPilotLicense.text = "Licencia: $license"
        actualizarUIHoras()
    }

    private fun actualizarUIHoras() {
        val pendingFlightHours = flightQueue.pendingSeconds(FlightLog.owner(this)) / 3600.0
        val horasFormat = "%.1f".format(Locale.US, loggedPilotHours + pendingFlightHours)

        tvCurrentFlightHours.text = horasFormat
        val tvPending = findViewById<TextView>(R.id.tv_pending_hours)
        if (pendingFlightHours > 0) {
            val pendientesFormat = "%.1f".format(Locale.US, pendingFlightHours)
            tvPending.text = "Sin sincronizar: $pendientesFormat h"
            tvPending.visibility = View.VISIBLE
            tvCurrentFlightHours.setTextColor(ContextCompat.getColor(this, R.color.nx_caution))
        } else {
            tvPending.visibility = View.GONE
            tvCurrentFlightHours.setTextColor(ContextCompat.getColor(this, R.color.nx_telemetry))
        }
    }

    private fun descargarHistorialDeTurbinas(silencioso: Boolean = false) {
        val selectedProjectId = prefsSafety.getString("last_selected_project_id", "") ?: ""

        if (selectedProjectId.isEmpty()) {
            if (!silencioso) mostrarToast("Selecciona un proyecto en la pantalla principal del Dron primero.")
            return
        }

        val inspectedTurbinesJson = prefsSafety.getString("cache_inspected_turbines_$selectedProjectId", "[]") ?: "[]"

        try {
            val insArray = JSONArray(inspectedTurbinesJson)
            val historyList = mutableListOf<Triple<String, String, String>>()

            for (i in 0 until insArray.length()) {
                val obj = insArray.getJSONObject(i)
                val name = obj.getString("turbine_name")
                val status = obj.optString("status", "Sin estado")
                val date = obj.optString("inspection_date", "Fecha no registrada").take(10)

                if (status == "Inspeccionada" || (status != "Pendiente" && status.isNotEmpty()) || date != "null") {
                    historyList.add(Triple(name, status, date))
                }
            }

            if (historyList.isEmpty() && !silencioso) {
                mostrarToast("No hay turbinas inspeccionadas localmente para este parque.")
            }

            lvInspectionHistory.adapter = object : ArrayAdapter<Triple<String, String, String>>(
                this, R.layout.item_nx_history, historyList
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = convertView ?: layoutInflater.inflate(R.layout.item_nx_history, parent, false)
                    val (turbina, estado, fecha) = getItem(position)!!
                    row.findViewById<TextView>(R.id.tv_history_turbine).text = turbina
                    row.findViewById<TextView>(R.id.tv_history_status).text = estado
                    // El caché guarda el texto "null" cuando el servidor no tiene fecha de inspección.
                    row.findViewById<TextView>(R.id.tv_history_date).text =
                        if (fecha.isBlank() || fecha == "null") "Sin fecha" else fecha
                    return row
                }
            }
            findViewById<TextView>(R.id.tv_inspected_count).text = historyList.size.toString()

        } catch (e: Exception) {
            mostrarToast("Error leyendo el historial local.")
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun mostrarToast(m: String) { runOnUiThread { Toast.makeText(this, m, Toast.LENGTH_SHORT).show() } }
}