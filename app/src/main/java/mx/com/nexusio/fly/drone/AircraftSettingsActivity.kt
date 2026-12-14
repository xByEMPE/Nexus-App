package mx.com.nexusio.fly.drone

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.tabs.TabLayout
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.v5.manager.KeyManager
import dji.v5.manager.diagnostic.DJIDeviceHealthInfo
import dji.v5.manager.diagnostic.DJIDeviceHealthInfoChangeListener
import dji.v5.manager.diagnostic.DeviceHealthManager
import dji.v5.manager.diagnostic.WarningLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mx.com.nexusio.fly.BuildConfig
import mx.com.nexusio.fly.R
import mx.com.nexusio.fly.drone.settings.Check
import mx.com.nexusio.fly.drone.settings.DjiDroneSettingsPort
import mx.com.nexusio.fly.drone.settings.DroneRestoreProvider
import mx.com.nexusio.fly.drone.settings.DroneSettingsController
import mx.com.nexusio.fly.drone.settings.Field
import mx.com.nexusio.fly.drone.settings.FieldRestoreIds
import mx.com.nexusio.fly.drone.settings.FieldState
import mx.com.nexusio.fly.drone.settings.ParsedInput
import mx.com.nexusio.fly.drone.settings.RcGpsNoFixException
import mx.com.nexusio.fly.drone.settings.RestoreOutcome
import mx.com.nexusio.fly.drone.settings.SettingsInput
import mx.com.nexusio.fly.drone.settings.SettingsRules
import mx.com.nexusio.fly.ui.NexusThemeMode
import mx.com.nexusio.fly.ui.UpdateManager

/**
 * Ajustes de aeronave por secciones. Lee los ajustes del dron al abrir y al conectarse, y escribe solo cuando el piloto
 * pulsa «Aplicar» (con validación y lectura de vuelta). Al abrir no se escribe nada, salvo una restauración de misión
 * pendiente con el dron en tierra.
 */
class AircraftSettingsActivity : AppCompatActivity() {

    // ==========================================
    // Estado del dron (HMS)
    // ==========================================
    private val propulsionErrors = mutableListOf<DJIDeviceHealthInfo>()
    private val avionicaErrors = mutableListOf<DJIDeviceHealthInfo>()
    private val posicionamientoErrors = mutableListOf<DJIDeviceHealthInfo>()
    private val bateriaErrors = mutableListOf<DJIDeviceHealthInfo>()
    private val rcErrors = mutableListOf<DJIDeviceHealthInfo>()
    private val transmisionErrors = mutableListOf<DJIDeviceHealthInfo>()
    private val camaraErrors = mutableListOf<DJIDeviceHealthInfo>()
    private val codigosIgnorados = listOf("0X1900D004", "0X1AFC0140", "0X18000000")
    /** Hay datos de salud solo si el dron está enlazado (KeyConnection), no solo porque llegó un callback. */
    private var diagnosticoRecibido = false

    private val healthListener = DJIDeviceHealthInfoChangeListener { infos ->
        runOnUiThread { procesarDiagnosticoDelDron(infos) }
    }

    // ==========================================
    // Ajustes del dron
    // ==========================================
    private enum class Kind { INT, DOUBLE, SWITCH, CHOICE }

    private class Choice(val value: String, @StringRes val label: Int)

    private class RowSpec(
        val field: Field,
        @StringRes val title: Int,
        val kind: Kind,
        @StringRes val unit: Int? = null,
        @StringRes val note: Int? = null,
        val choices: List<Choice> = emptyList(),
    )

    private class Message(val text: String, @ColorRes val color: Int)

    private class SettingRow(val spec: RowSpec, val root: View) {
        val note: TextView = root.findViewById(R.id.tv_setting_note)
        val edit: EditText = root.findViewById(R.id.et_setting_value)
        val unit: TextView = root.findViewById(R.id.tv_setting_unit)
        val switch: SwitchMaterial = root.findViewById(R.id.sw_setting_value)
        val group: RadioGroup = root.findViewById(R.id.rg_setting_choice)
        val radios: List<RadioButton> = listOf(
            root.findViewById(R.id.rb_setting_choice_1),
            root.findViewById(R.id.rb_setting_choice_2),
            root.findViewById(R.id.rb_setting_choice_3),
        )
        val apply: MaterialButton = root.findViewById(R.id.btn_setting_apply)
        val status: TextView = root.findViewById(R.id.tv_setting_status)

        /** Último estado del dron para esta fila (null = aún no leído). */
        var state: FieldState? = null

        /** Mensaje pasajero (entrada no válida, rechazo, enviando) que tapa al del estado. */
        var message: Message? = null
    }

    private val port = DjiDroneSettingsPort()
    private val controller = DroneSettingsController(port)
    private val restorer by lazy { DroneRestoreProvider.restorer(applicationContext) }
    private val rows = LinkedHashMap<Field, SettingRow>()

    /** Estado conocido de cada ajuste para las validaciones cruzadas (un fallo sin valor no borra el último). */
    private val known = HashMap<Field, FieldState>()
    private val applying = HashSet<Field>()

    private var droneConnected = false
    private var loading = false
    /** La última restauración no pudo aplicarse (dron en vuelo o misión abierta) y quedan ajustes de misión pendientes. */
    private var restorePending = false
    private var reloadRequested = false
    private var homeBusy = false

    /** Dueño propio de la escucha de conexión: la de salud (onResume/onPause) usa `this`. */
    private val connectionListenOwner = Any()

    private lateinit var sections: List<View>
    private lateinit var tabs: TabLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        NexusThemeMode.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_aircraft_settings)

        findViewById<View>(R.id.btn_settings_back).setOnClickListener { finish() }

        configurarSecciones(savedInstanceState?.getInt(STATE_TAB) ?: 0)

        configurarClickTarjeta(R.id.card_propulsion, "Propulsion", propulsionErrors)
        configurarClickTarjeta(R.id.card_avionica, "Avionica", avionicaErrors)
        configurarClickTarjeta(R.id.card_posicionamiento, "Posicionamiento", posicionamientoErrors)
        configurarClickTarjeta(R.id.card_bateria, "Bateria", bateriaErrors)
        configurarClickTarjeta(R.id.card_rc, "Control Remoto", rcErrors)
        configurarClickTarjeta(R.id.card_transmision, "Transmision", transmisionErrors)
        configurarClickTarjeta(R.id.card_camara, "Camara", camaraErrors)

        construirFilas()
        configurarPuntoDeOrigen()
        configurarAplicacion()

        escucharConexionDelDron()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tabs.selectedTabPosition)
    }

    override fun onDestroy() {
        try { KeyManager.getInstance().cancelListen(connectionListenOwner) } catch (_: Exception) { }
        super.onDestroy()
    }

    // ==========================================
    // SECCIONES
    // ==========================================
    private fun configurarSecciones(inicial: Int) {
        tabs = findViewById(R.id.tabs_settings)
        sections = listOf(
            findViewById(R.id.section_status),
            findViewById(R.id.section_flight),
            findViewById(R.id.section_safety),
            findViewById(R.id.section_home),
            findViewById(R.id.section_app),
        )
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = mostrarSeccion(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        val index = inicial.coerceIn(0, sections.lastIndex)
        tabs.getTabAt(index)?.select()
        mostrarSeccion(index)
    }

    private fun mostrarSeccion(index: Int) {
        sections.forEachIndexed { i, v -> v.visibility = if (i == index) View.VISIBLE else View.GONE }
    }

    // ==========================================
    // FILAS DE AJUSTES
    // ==========================================
    private fun construirFilas() {
        val failsafe = listOf(
            Choice("GOHOME", R.string.settings_failsafe_gohome),
            Choice("HOVER", R.string.settings_failsafe_hover),
            Choice("LANDING", R.string.settings_failsafe_landing),
        )
        val avoidance = listOf(
            Choice("BRAKE", R.string.settings_avoid_brake),
            Choice("BYPASS", R.string.settings_avoid_bypass),
            Choice("CLOSE", R.string.settings_avoid_close),
        )
        val m = R.string.settings_unit_m
        val pct = R.string.settings_unit_pct
        val grupos = listOf(
            R.id.layout_rows_limits to listOf(
                RowSpec(Field.HEIGHT_LIMIT, R.string.settings_height_limit, Kind.INT, m, R.string.settings_note_limits),
                RowSpec(Field.DISTANCE_LIMIT_ENABLED, R.string.settings_distance_limit_enabled, Kind.SWITCH),
                RowSpec(Field.DISTANCE_LIMIT, R.string.settings_distance_limit, Kind.INT, m, R.string.settings_note_limits),
            ),
            R.id.layout_rows_rth to listOf(
                RowSpec(Field.RTH_HEIGHT, R.string.settings_rth_height, Kind.INT, m, R.string.settings_note_rth),
            ),
            R.id.layout_rows_failsafe to listOf(
                RowSpec(Field.FAILSAFE, R.string.settings_failsafe, Kind.CHOICE, note = R.string.settings_note_failsafe, choices = failsafe),
            ),
            R.id.layout_rows_avoidance to listOf(
                RowSpec(Field.AVOID_TYPE, R.string.settings_avoid_type, Kind.CHOICE, note = R.string.settings_note_avoidance, choices = avoidance),
            ),
            R.id.layout_rows_avoid_distances to listOf(
                RowSpec(Field.AVOID_H_BRAKE, R.string.settings_avoid_h_brake, Kind.DOUBLE, m),
                RowSpec(Field.AVOID_H_WARN, R.string.settings_avoid_h_warn, Kind.DOUBLE, m),
                RowSpec(Field.AVOID_UP_BRAKE, R.string.settings_avoid_up_brake, Kind.DOUBLE, m),
                RowSpec(Field.AVOID_UP_WARN, R.string.settings_avoid_up_warn, Kind.DOUBLE, m),
                RowSpec(Field.AVOID_DOWN_BRAKE, R.string.settings_avoid_down_brake, Kind.DOUBLE, m),
                RowSpec(Field.AVOID_DOWN_WARN, R.string.settings_avoid_down_warn, Kind.DOUBLE, m),
            ),
            R.id.layout_rows_battery to listOf(
                RowSpec(Field.BATTERY_LOW, R.string.settings_battery_low, Kind.INT, pct),
                RowSpec(Field.BATTERY_SERIOUS, R.string.settings_battery_serious, Kind.INT, pct),
            ),
        )
        val inflater = LayoutInflater.from(this)
        for ((containerId, specs) in grupos) {
            val container = findViewById<ViewGroup>(containerId)
            for (spec in specs) {
                val view = inflater.inflate(R.layout.view_nx_setting_row, container, false)
                container.addView(view)
                val row = SettingRow(spec, view)
                prepararFila(row)
                rows[spec.field] = row
                pintarFila(row)
            }
        }
    }

    private fun prepararFila(row: SettingRow) {
        val spec = row.spec
        row.root.findViewById<TextView>(R.id.tv_setting_title).setText(spec.title)
        spec.note?.let { row.note.setText(it); row.note.visibility = View.VISIBLE }
        when (spec.kind) {
            Kind.INT, Kind.DOUBLE -> {
                row.edit.visibility = View.VISIBLE
                row.edit.inputType = if (spec.kind == Kind.DOUBLE) {
                    android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                } else {
                    android.text.InputType.TYPE_CLASS_NUMBER
                }
                spec.unit?.let { row.unit.setText(it); row.unit.visibility = View.VISIBLE }
            }
            Kind.SWITCH -> {
                row.switch.visibility = View.VISIBLE
                row.switch.setOnCheckedChangeListener { _, on -> row.switch.setText(if (on) R.string.settings_on else R.string.settings_off) }
                row.switch.setText(R.string.settings_off)
            }
            Kind.CHOICE -> {
                row.group.visibility = View.VISIBLE
                row.radios.forEachIndexed { i, rb -> rb.setText(spec.choices[i].label) }
            }
        }
        row.apply.setOnClickListener { aplicar(row) }
    }

    /** Pone en el campo el valor que tiene el dron. */
    private fun llenarCampo(row: SettingRow, value: Any?) {
        if (value == null) return
        when (row.spec.kind) {
            Kind.INT, Kind.DOUBLE -> row.edit.setText(SettingsInput.format(value))
            Kind.SWITCH -> (value as? Boolean)?.let { row.switch.isChecked = it }
            Kind.CHOICE -> {
                val i = row.spec.choices.indexOfFirst { it.value == value }
                if (i >= 0) row.group.check(row.radios[i].id) else row.group.clearCheck()
            }
        }
    }

    /** Texto de un valor del dron para el estado de la fila: «500 m», «Mantener posición», «Activado». */
    private fun textoDeValor(row: SettingRow, value: Any): String = when (row.spec.kind) {
        Kind.INT, Kind.DOUBLE -> SettingsInput.format(value) + (row.spec.unit?.let { " " + getString(it) } ?: "")
        Kind.SWITCH -> getString(if (value == true) R.string.settings_on else R.string.settings_off)
        Kind.CHOICE -> row.spec.choices.firstOrNull { it.value == value }?.let { getString(it.label) } ?: value.toString()
    }

    private fun pintarFila(row: SettingRow) {
        val state = row.state
        val (text, color) = row.message?.let { it.text to it.color } ?: when (state) {
            null -> null to R.color.nx_fg_muted
            FieldState.Unavailable -> getString(R.string.settings_status_unavailable) to R.color.nx_fg_muted
            is FieldState.Value -> getString(R.string.settings_status_current, textoDeValor(row, state.v)) to R.color.nx_fg_muted
            is FieldState.Saved -> getString(R.string.settings_status_saved) to R.color.nx_telemetry
            is FieldState.Adjusted -> getString(R.string.settings_status_adjusted, textoDeValor(row, state.drone)) to R.color.nx_caution
            is FieldState.Error -> {
                // Tras no responder, si la relectura trajo el valor real, se muestra junto al error.
                val v = state.v
                val text = if (state.readBack && v != null) {
                    state.message + " · " + getString(R.string.settings_status_current, textoDeValor(row, v))
                } else {
                    state.message
                }
                text to R.color.nx_critical
            }
        }
        if (text == null) {
            row.status.visibility = View.GONE
        } else {
            row.status.text = text
            row.status.setTextColor(ContextCompat.getColor(this, color))
            row.status.visibility = View.VISIBLE
        }

        if (row.spec.field == Field.AVOID_TYPE) {
            // «Esquivar» solo se ofrece si el dron ya lo tiene puesto.
            val current = SettingsInput.valueOf(state)
            row.spec.choices.forEachIndexed { i, c ->
                row.radios[i].visibility = if (SettingsRules.avoidTypeOffered(c.value, current)) View.VISIBLE else View.GONE
            }
        }

        val enabled = droneConnected && !loading && state != null && state != FieldState.Unavailable &&
            row.spec.field !in applying
        row.edit.isEnabled = enabled
        row.switch.isEnabled = enabled
        row.radios.forEach { it.isEnabled = enabled }
        row.apply.isEnabled = enabled
        row.root.alpha = if (enabled || row.spec.field in applying) 1f else 0.55f
    }

    private fun pintarTodo() {
        rows.values.forEach { pintarFila(it) }
        pintarOrigen()
        pintarAviso()
    }

    private fun pintarAviso() {
        val notice = findViewById<View>(R.id.layout_settings_notice)
        val progress = findViewById<ProgressBar>(R.id.pb_settings_loading)
        val icon = findViewById<View>(R.id.iv_settings_notice)
        val text = findViewById<TextView>(R.id.tv_settings_notice)
        when {
            !droneConnected -> {
                notice.visibility = View.VISIBLE
                progress.visibility = View.GONE
                icon.visibility = View.VISIBLE
                text.setText(R.string.settings_notice_disconnected)
            }
            loading -> {
                notice.visibility = View.VISIBLE
                progress.visibility = View.VISIBLE
                icon.visibility = View.GONE
                text.setText(R.string.settings_notice_loading)
            }
            restorePending -> {
                notice.visibility = View.VISIBLE
                progress.visibility = View.GONE
                icon.visibility = View.VISIBLE
                text.setText(R.string.settings_notice_restore_pending)
            }
            else -> notice.visibility = View.GONE
        }
    }

    // ==========================================
    // CONEXIÓN, RESTAURACIÓN Y LECTURA
    // ==========================================
    private fun escucharConexionDelDron() {
        val key = KeyTools.createKey(FlightControllerKey.KeyConnection)
        try {
            KeyManager.getInstance().listen(key, connectionListenOwner) { _, conectado ->
                runOnUiThread { alCambiarConexion(conectado == true) }
            }
        } catch (_: Exception) { }
        val ahora = try { KeyManager.getInstance().getValue(key) == true } catch (_: Exception) { false }
        droneConnected = ahora
        if (ahora) cargarAjustes() else pintarTodo()
    }

    private fun alCambiarConexion(conectado: Boolean) {
        if (isFinishing || isDestroyed) return
        val antes = droneConnected
        droneConnected = conectado
        if (conectado && !antes) cargarAjustes() else pintarTodo()
    }

    /** Restauración pendiente (solo en tierra y al mismo dron) y luego lectura de todos los ajustes. Una a la vez. */
    private fun cargarAjustes() {
        if (isFinishing || isDestroyed) return
        if (loading) {
            reloadRequested = true
            return
        }
        loading = true
        reloadRequested = false
        pintarTodo()
        lifecycleScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        restorer.restoreIfLanded()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
                when (outcome) {
                    RestoreOutcome.APPLIED -> toast(getString(R.string.main_drone_restore_applied))
                    RestoreOutcome.PARTIAL -> toast(getString(R.string.main_drone_restore_partial))
                    else -> Unit
                }
                restorePending = outcome == RestoreOutcome.IN_FLIGHT || outcome == RestoreOutcome.MISSION_ACTIVE
                val leidos = controller.loadAll()
                // Si el dron se desconectó a media lectura, lo leído no vale («No disponible» sería falso): se
                // conserva lo anterior y la reconexión vuelve a leer.
                if (!droneConnected) return@launch
                known.clear()
                known.putAll(leidos)
                for ((field, state) in leidos) {
                    val row = rows[field] ?: continue
                    row.state = state
                    row.message = null
                    llenarCampo(row, SettingsInput.valueOf(state))
                }
            } finally {
                loading = false
                if (!isDestroyed) pintarTodo()
            }
            if (reloadRequested && droneConnected) cargarAjustes()
        }
    }

    // ==========================================
    // APLICAR
    // ==========================================
    private fun aplicar(row: SettingRow) {
        val field = row.spec.field
        if (!droneConnected || loading || field in applying) return
        val value: Any = when (row.spec.kind) {
            Kind.INT, Kind.DOUBLE -> when (val p = SettingsInput.parseNumber(field, row.edit.text.toString())) {
                is ParsedInput.Ok -> p.value
                is ParsedInput.Invalid -> {
                    val res = when (p.reason) {
                        ParsedInput.Reason.EMPTY -> R.string.settings_input_empty
                        ParsedInput.Reason.NOT_INTEGER -> R.string.settings_input_not_integer
                        ParsedInput.Reason.NOT_NUMBER -> R.string.settings_input_not_number
                    }
                    mostrarMensaje(row, getString(res), R.color.nx_critical)
                    return
                }
            }
            Kind.SWITCH -> row.switch.isChecked
            Kind.CHOICE -> {
                val i = row.radios.indexOfFirst { it.id == row.group.checkedRadioButtonId }
                if (i < 0) {
                    mostrarMensaje(row, getString(R.string.settings_input_pick), R.color.nx_critical)
                    return
                }
                row.spec.choices[i].value
            }
        }
        when (val check = controller.check(field, value, known)) {
            Check.Ok -> enviar(row, value)
            is Check.Rejected -> mostrarMensaje(row, check.reason, R.color.nx_critical)
            Check.NeedsPermitConfirm -> AlertDialog.Builder(this)
                .setMessage(R.string.settings_permit_confirm)
                .setPositiveButton(R.string.settings_permit_continue) { _, _ -> enviar(row, value) }
                .setNegativeButton(R.string.settings_cancel, null)
                .show()
        }
    }

    private fun mostrarMensaje(row: SettingRow, text: String, @ColorRes color: Int) {
        row.message = Message(text, color)
        pintarFila(row)
    }

    private fun enviar(row: SettingRow, value: Any) {
        val field = row.spec.field
        if (!droneConnected || loading || field in applying) {
            // P. ej. «Continuar» del aviso de permiso tras desconectarse el dron: que no parezca enviado.
            mostrarMensaje(row, getString(R.string.settings_not_ready), R.color.nx_critical)
            return
        }
        applying += field
        row.message = Message(getString(R.string.settings_status_sending), R.color.nx_fg_muted)
        pintarFila(row)
        lifecycleScope.launch {
            val result = try {
                // Bajo el cerrojo de la restauración: si se guarda, lo que una misión dejó pendiente para este ajuste se
                // descarta (si no, la restauración pisaría al aterrizar el valor que el piloto acaba de elegir).
                val change = withContext(Dispatchers.IO) {
                    restorer.manualChange(
                        FieldRestoreIds.of(field, value),
                        change = { controller.apply(field, value) },
                        succeeded = { it is FieldState.Saved || it is FieldState.Adjusted },
                    )
                }
                if (!change.pendingLeft && restorePending) {
                    restorePending = false
                    pintarAviso()
                }
                change.result
            } finally {
                applying -= field
            }
            known[field] = SettingsInput.known(known[field], result)
            row.state = result
            row.message = null
            if (result is FieldState.Saved || result is FieldState.Adjusted || (result is FieldState.Error && result.readBack)) {
                llenarCampo(row, SettingsInput.valueOf(result))
            }
            pintarFila(row)
        }
    }

    // ==========================================
    // PUNTO DE ORIGEN
    // ==========================================
    private var homeMessage: Message? = null

    private fun configurarPuntoDeOrigen() {
        findViewById<Button>(R.id.btn_home_to_drone).setOnClickListener { fijarOrigen(enControl = false) }
        findViewById<Button>(R.id.btn_home_to_rc).setOnClickListener { fijarOrigen(enControl = true) }
    }

    private fun fijarOrigen(enControl: Boolean) {
        if (!droneConnected || loading || homeBusy) return
        homeBusy = true
        homeMessage = Message(getString(R.string.settings_status_sending), R.color.nx_fg_muted)
        pintarOrigen()
        lifecycleScope.launch {
            val msg = try {
                val ok = withTimeoutOrNull(HOME_TIMEOUT_MS) {
                    if (enControl) port.setHomeToController() else port.setHomeToAircraft()
                    true
                }
                if (ok == null) {
                    Message(getString(R.string.settings_no_response), R.color.nx_critical)
                } else {
                    val res = if (enControl) R.string.settings_home_saved_rc else R.string.settings_home_saved_aircraft
                    Message(getString(res), R.color.nx_telemetry)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnsupportedOperationException) {
                // Este control no tiene la clave de GPS: la opción no sirve en este equipo.
                findViewById<View>(R.id.layout_home_rc).visibility = View.GONE
                Message(getString(R.string.settings_home_rc_unavailable), R.color.nx_caution)
            } catch (e: RcGpsNoFixException) {
                // Tiene GPS pero aún sin posición: se conserva la opción para reintentar.
                Message(getString(R.string.settings_home_rc_no_fix), R.color.nx_caution)
            } catch (e: Exception) {
                Message(e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.settings_drone_error), R.color.nx_critical)
            } finally {
                homeBusy = false
            }
            homeMessage = msg
            pintarOrigen()
        }
    }

    private fun pintarOrigen() {
        val enabled = droneConnected && !loading && !homeBusy
        findViewById<View>(R.id.btn_home_to_drone).isEnabled = enabled
        findViewById<View>(R.id.btn_home_to_rc).isEnabled = enabled
        findViewById<View>(R.id.layout_home_card).alpha = if (droneConnected && !loading) 1f else 0.55f
        val status = findViewById<TextView>(R.id.tv_home_status)
        val m = homeMessage
        if (m == null) {
            status.visibility = View.GONE
        } else {
            status.text = m.text
            status.setTextColor(ContextCompat.getColor(this, m.color))
            status.visibility = View.VISIBLE
        }
    }

    // ==========================================
    // APLICACIÓN
    // ==========================================
    private fun configurarAplicacion() {
        findViewById<TextView>(R.id.tv_settings_app_version).text =
            getString(R.string.settings_app_version, BuildConfig.VERSION_NAME)

        findViewById<Button>(R.id.btn_check_updates).setOnClickListener {
            toast(getString(R.string.settings_checking_updates))
            // 'true': respuesta visual aunque no haya actualización
            UpdateManager(this).checkForUpdates(BuildConfig.VERSION_CODE, true)
        }

        val historyContainer = findViewById<LinearLayout>(R.id.layout_version_history)
        val updateManager = UpdateManager(this)
        updateManager.fetchVersionHistory { jsonArray ->
            if (jsonArray == null || jsonArray.length() == 0) {
                val tvEmpty = TextView(this).apply {
                    setText(R.string.settings_no_versions)
                    setTextColor(ContextCompat.getColor(this@AircraftSettingsActivity, R.color.nx_fg_muted))
                    setPadding(0, 16, 0, 16)
                }
                historyContainer.addView(tvEmpty)
                return@fetchVersionHistory
            }

            // Un botón por cada versión publicada
            for (i in 0 until jsonArray.length()) {
                val item = jsonArray.getJSONObject(i)
                val vCode = item.getInt("version_code")
                val vName = item.getString("version_name")
                val apkUrl = item.getString("apk_url")

                val btnVersion = MaterialButton(this).apply {
                    text = getString(R.string.settings_install_version, vName)
                    isAllCaps = false
                    backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this@AircraftSettingsActivity, R.color.nx_surface_raised))
                    strokeColor = ColorStateList.valueOf(ContextCompat.getColor(this@AircraftSettingsActivity, R.color.nx_border_strong))
                    strokeWidth = (resources.displayMetrics.density).toInt().coerceAtLeast(1)
                    cornerRadius = (6 * resources.displayMetrics.density).toInt()
                    setTextColor(ContextCompat.getColor(this@AircraftSettingsActivity, R.color.nx_fg))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        setMargins(0, 8, 0, 8)
                    }
                    // Descarga esta versión con el proceso de actualización de la app
                    setOnClickListener {
                        updateManager.iniciarProcesoDeActualizacion(apkUrl, "nexusapp_v$vCode.apk", vName)
                    }
                }
                historyContainer.addView(btnVersion)
            }
        }
    }

    // ==========================================
    // HMS
    // ==========================================
    override fun onResume() {
        super.onResume()
        try { DeviceHealthManager.getInstance().addDJIDeviceHealthInfoChangeListener(healthListener) } catch (_: Exception) { }
        try {
            KeyManager.getInstance().listen(KeyTools.createKey(FlightControllerKey.KeyConnection), this) { _, conectado ->
                runOnUiThread {
                    diagnosticoRecibido = conectado == true
                    procesarDiagnosticoDelDron(estadoActualDeSalud())
                }
            }
        } catch (_: Exception) { }
        diagnosticoRecibido = try {
            KeyManager.getInstance().getValue(KeyTools.createKey(FlightControllerKey.KeyConnection)) == true
        } catch (_: Exception) { false }
        procesarDiagnosticoDelDron(estadoActualDeSalud())
    }

    override fun onPause() {
        super.onPause()
        try { DeviceHealthManager.getInstance().removeDJIDeviceHealthInfoChangeListener(healthListener) } catch (_: Exception) { }
        try { KeyManager.getInstance().cancelListen(this) } catch (_: Exception) { }
    }

    private fun procesarDiagnosticoDelDron(infos: List<DJIDeviceHealthInfo>?) {
        propulsionErrors.clear(); avionicaErrors.clear(); posicionamientoErrors.clear()
        bateriaErrors.clear(); rcErrors.clear(); transmisionErrors.clear(); camaraErrors.clear()

        infos?.forEach { info ->
            val code = info.informationCode()?.uppercase() ?: ""
            if (codigosIgnorados.contains(code)) return@forEach
            val textoClave = "${info.title()} ${info.description()}".lowercase()
            when {
                textoClave.contains("motor") -> propulsionErrors.add(info)
                textoClave.contains("bat") -> bateriaErrors.add(info)
                textoClave.contains("gimbal") -> camaraErrors.add(info)
                textoClave.contains("gps") || textoClave.contains("vision") -> posicionamientoErrors.add(info)
                textoClave.contains("rc") -> rcErrors.add(info)
                textoClave.contains("signal") -> transmisionErrors.add(info)
                else -> avionicaErrors.add(info)
            }
        }
        actualizarColor(R.id.card_propulsion, R.id.tv_status_propulsion, propulsionErrors)
        actualizarColor(R.id.card_avionica, R.id.tv_status_avionica, avionicaErrors)
        actualizarColor(R.id.card_posicionamiento, R.id.tv_status_posicionamiento, posicionamientoErrors)
        actualizarColor(R.id.card_bateria, R.id.tv_status_bateria, bateriaErrors)
        actualizarColor(R.id.card_rc, R.id.tv_status_rc, rcErrors)
        actualizarColor(R.id.card_transmision, R.id.tv_status_transmision, transmisionErrors)
        actualizarColor(R.id.card_camara, R.id.tv_status_camara, camaraErrors)
    }

    private fun actualizarColor(cardId: Int, tvId: Int, errors: List<DJIDeviceHealthInfo>) {
        val card = findViewById<LinearLayout>(cardId)
        val tvStatus = findViewById<TextView>(tvId)
        val severidades = errors.mapNotNull { it.warningLevel().toSeverity() }
        val estado = HealthStatus.of(diagnosticoRecibido, severidades)
        val (fondo, color, icono) = when (estado) {
            HealthState.NO_DATA -> Triple(R.drawable.bg_nx_health_nodata, R.color.nx_fg_muted, 0)
            HealthState.NORMAL -> Triple(R.drawable.bg_nx_health_normal, R.color.nx_telemetry, R.drawable.ic_nx_check_sm)
            HealthState.WARNING -> Triple(R.drawable.bg_nx_health_warning, R.color.nx_caution, R.drawable.ic_nx_alert_sm)
            HealthState.FAILURE -> Triple(R.drawable.bg_nx_health_failure, R.color.nx_critical, R.drawable.ic_nx_alert_sm)
        }
        card.setBackgroundResource(fondo)
        tvStatus.text = HealthStatus.label(estado, severidades.size)
        val c = ContextCompat.getColor(this, color)
        tvStatus.setTextColor(c)
        tvStatus.setCompoundDrawablesRelativeWithIntrinsicBounds(icono, 0, 0, 0)
        tvStatus.compoundDrawableTintList = ColorStateList.valueOf(c)
    }

    /** NORMAL no cuenta como incidencia. */
    private fun WarningLevel?.toSeverity(): Severity? = when (this) {
        WarningLevel.SERIOUS_WARNING -> Severity.SERIOUS
        WarningLevel.WARNING -> Severity.WARNING
        WarningLevel.CAUTION -> Severity.CAUTION
        WarningLevel.NOTICE, WarningLevel.UNKNOWN, null -> Severity.NOTICE
        WarningLevel.NORMAL -> null
    }

    private fun estadoActualDeSalud(): List<DJIDeviceHealthInfo>? =
        try { DeviceHealthManager.getInstance().currentDJIDeviceHealthInfos } catch (_: Exception) { null }

    private fun configurarClickTarjeta(cardId: Int, nombre: String, lista: List<DJIDeviceHealthInfo>) {
        findViewById<LinearLayout>(cardId).setOnClickListener {
            val msg = if (!diagnosticoRecibido) "Sin datos del dron todavía. Enlaza el dron para ver su estado."
            else if (lista.isEmpty()) "Estado óptimo" else lista.joinToString("\n") { "${it.title()}: ${it.description()}" }
            mostrarDialogo(nombre, msg)
        }
    }

    private fun mostrarDialogo(titulo: String, mensaje: String) {
        AlertDialog.Builder(this).setTitle(titulo).setMessage(mensaje).setPositiveButton("CERRAR", null).show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val STATE_TAB = "settings_tab"
        const val HOME_TIMEOUT_MS = 8_000L
    }
}
