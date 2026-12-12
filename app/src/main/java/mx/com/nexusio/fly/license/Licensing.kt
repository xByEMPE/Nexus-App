package mx.com.nexusio.fly.license

import android.content.Context
import mx.com.nexusio.fly.BuildConfig
import mx.com.nexusio.fly.ui.BackendConfig
import mx.com.nexusio.fly.ui.SessionManager
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

enum class SyncOutcome { SYNCED, OFFLINE, NO_RC, REFUSED, FAILED }

/**
 * Lo que la pantalla muestra de la licencia de un proyecto. Sin lote pero con un rechazo guardado,
 * [packageCode] es `""` y los números son 0: solo [lastRefusal] tiene sentido.
 */
data class LicenseView(
    val packageCode: String,
    val machinesConfirmed: Int,
    val machinesTotal: Int,
    val freePermits: Int,
    /** Último código con que el servidor negó el lote (`license_inactive`, `controller_limit`, ...); `null` si no hay. */
    val lastRefusal: String?,
)

/**
 * Fachada de licencias para las pantallas: un [LicenseLedger] por proyecto, el `install_id` de la instalación,
 * el último rechazo por proyecto y la sincronización con `license-lease`.
 *
 * Hilos: el estado se protege con un candado; [sync] además se serializa con otro y suelta el de estado mientras
 * espera la red, para que [checkStart]/[onMissionStart] (hilo principal) nunca esperen una petición HTTP. Es
 * seguro porque la bitácora acusa por `client_event_id`: un evento agregado durante el envío no va en el reporte
 * enviado y se manda en la siguiente vuelta.
 *
 * [preflight] se consulta antes de armar el reporte (armarlo marca el lote como reportado): `null` si se puede
 * enviar; si no, el resultado que se tomaría de [send] (`Offline` sin red, `Failed` sin sesión).
 */
class Licensing(
    private val storage: LicenseStorage,
    private val publicKey: String,
    private val serials: RcSerialSource,
    private val send: (JSONObject) -> SyncResult,
    private val clock: () -> String,
    private val preflight: () -> SyncResult? = { null },
) {
    private val lock = Any()
    private val syncLock = Any()

    private var loaded = false
    private var installId = ""

    /** Ledgers guardados de proyectos que aún no se abren en esta ejecución (se conservan tal cual al guardar). */
    private var storedLedgers = JSONObject()
    private val ledgers = HashMap<String, LicenseLedger>()
    private val refusals = HashMap<String, String>()

    fun installId(): String = synchronized(lock) {
        ensureLoaded()
        installId
    }

    /**
     * Bloqueante (red): llamar fuera del hilo principal. Hasta [MAX_CALLS] llamadas: la primera siempre que haga
     * falta (sin lote, lote de otro RC, eventos o recarga); las siguientes solo mientras queden eventos sin acuse.
     * Así la recarga (reporte vacío) se manda a lo más una vez por llamada.
     */
    fun sync(projectId: String): SyncOutcome = synchronized(syncLock) {
        val rc = synchronized(lock) {
            ensureLoaded()
            serials.rcSerial() ?: ledger(projectId).lease()?.rcSerial
        } ?: return SyncOutcome.NO_RC

        when (try { preflight() } catch (e: Exception) { SyncResult.Failed("internal_error", 0) }) {
            null -> Unit
            SyncResult.Offline -> return SyncOutcome.OFFLINE
            else -> return SyncOutcome.FAILED
        }

        var calls = 0
        while (calls < MAX_CALLS) {
            val (body, sent) = synchronized(lock) {
                val ledger = ledger(projectId)
                val lease = ledger.lease()
                val needLease = lease == null || lease.rcSerial != rc
                if (calls > 0 && !needLease && ledger.events().isEmpty()) return SyncOutcome.SYNCED
                val report = ledger.buildReport()
                if (report == null && !needLease) return SyncOutcome.SYNCED
                // La marca de reportado debe sobrevivir aunque la app muera durante el envío.
                if (!persist()) return SyncOutcome.FAILED
                requestBody(projectId, rc, report) to report
            }
            val result = try {
                send(body)
            } catch (e: Exception) {
                return SyncOutcome.FAILED
            }
            calls++
            synchronized(lock) {
                val ledger = ledger(projectId)
                when (result) {
                    is SyncResult.Ok -> {
                        if (!ledger.adopt(result.lease, sent, installId, rc)) return SyncOutcome.FAILED
                        refusals.remove(projectId)
                        persist()
                    }
                    is SyncResult.Refused -> {
                        ledger.acknowledgeRefused(sent)
                        refusals[projectId] = result.code
                        persist()
                        return SyncOutcome.REFUSED
                    }
                    is SyncResult.Failed -> {
                        if (result.code == LEASE_NOT_FOUND) {
                            // El servidor ya no conoce el lote reportado para esta instalación: esos eventos
                            // nunca se podrán acusar y trabarían la bitácora para siempre. Se descartan junto
                            // con el lote; la siguiente sincronización pide uno nuevo.
                            ledger.acknowledgeRefused(sent)
                            refusals[projectId] = result.code
                            persist()
                            return SyncOutcome.FAILED
                        }
                        if (result.code !in LICENSE_GONE) return SyncOutcome.FAILED
                        ledger.clearLease()
                        refusals[projectId] = result.code
                        persist()
                        return SyncOutcome.REFUSED
                    }
                    SyncResult.Offline -> return SyncOutcome.OFFLINE
                }
            }
        }
        SyncOutcome.SYNCED
    }

    /** Sin efectos: ¿se puede empezar esta turbina con el RC conectado? */
    fun checkStart(projectId: String, assetId: String, method: String): StartDecision = synchronized(lock) {
        ensureLoaded()
        ledger(projectId).canStart(assetId, method, serials.rcSerial())
    }

    /** Al empezar la misión de una turbina: la reserva (si es nueva y está permitido) y guarda. Sin red. */
    fun onMissionStart(projectId: String, assetId: String, method: String): StartDecision = synchronized(lock) {
        ensureLoaded()
        val ledger = ledger(projectId)
        val before = ledger.events().size
        val decision = ledger.recordReserved(
            assetId, method, serials.rcSerial(), serials.aircraftSerial(), clock(), UUID.randomUUID().toString()
        )
        if (ledger.events().size != before) persist()
        decision
    }

    /** Al terminar una turbina: agrega `completed` (si corresponde) y guarda. Sin red. */
    fun onTurbineCompleted(projectId: String, assetId: String, method: String) {
        synchronized(lock) {
            ensureLoaded()
            val added = ledger(projectId).recordCompleted(
                assetId, method, serials.aircraftSerial(), clock(), UUID.randomUUID().toString()
            )
            if (added) persist()
        }
    }

    /** `null` si no hay lote ni rechazo guardado. */
    fun status(projectId: String): LicenseView? = synchronized(lock) {
        ensureLoaded()
        val ledger = ledger(projectId)
        val refusal = refusals[projectId]
        val lease = ledger.lease()
            ?: return if (refusal == null) null else LicenseView("", 0, 0, 0, refusal)
        LicenseView(lease.packageCode, lease.machinesConfirmed, lease.machinesTotal, ledger.freePermits(), refusal)
    }

    // --- estado (siempre con `lock`) ---

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val state = try {
            storage.load()
        } catch (e: Exception) {
            null
        }
        val id = (state?.opt(K_INSTALL) as? String)?.takeIf { LedgerEvent.isUuid(it) }
        if (state == null || id == null) {
            // Sin install_id válido no se puede acusar ningún reporte guardado (el servidor los busca por
            // lease_id + install_id): se empieza de cero.
            installId = UUID.randomUUID().toString()
            persist()
            return
        }
        installId = id
        storedLedgers = state.opt(K_LEDGERS) as? JSONObject ?: JSONObject()
        (state.opt(K_REFUSALS) as? JSONObject)?.let { r ->
            for (k in r.keys()) (r.opt(k) as? String)?.takeIf { it.isNotEmpty() }?.let { refusals[k] = it }
        }
    }

    private fun ledger(projectId: String): LicenseLedger = ledgers.getOrPut(projectId) {
        (storedLedgers.opt(projectId) as? JSONObject)?.let { LicenseLedger.fromJson(it, projectId, publicKey) }
            ?: LicenseLedger(projectId, publicKey)
    }

    private fun persist(): Boolean = try {
        val all = JSONObject()
        for (k in storedLedgers.keys()) if (k !in ledgers) all.put(k, storedLedgers.get(k))
        ledgers.forEach { (k, v) -> all.put(k, v.toJson()) }
        val refused = JSONObject()
        refusals.forEach { (k, v) -> refused.put(k, v) }
        storage.save(JSONObject().put(K_INSTALL, installId).put(K_LEDGERS, all).put(K_REFUSALS, refused))
        true
    } catch (e: Exception) {
        false
    }

    private fun requestBody(projectId: String, rc: String, report: Report?): JSONObject = JSONObject()
        .put("project_id", projectId)
        .put("rc_serial", rc)
        .put("install_id", installId)
        .apply { if (report != null) put("report", report.toJson()) }

    private companion object {
        const val MAX_CALLS = 5
        const val K_INSTALL = "install_id"
        const val K_LEDGERS = "ledgers"
        const val K_REFUSALS = "refusals"
        const val LEASE_NOT_FOUND = "lease_not_found"

        /** Errores que significan que ya no hay licencia utilizable: se descarta el lote (la bitácora se conserva). */
        val LICENSE_GONE = setOf("license_missing", "license_inactive", "controller_revoked", "forbidden_project")
    }
}

/** Instancia única de la app, con almacén cifrado, seriales de DJI y la sesión de Supabase. */
object LicensingProvider {

    private const val FUNCTION_PATH = "/functions/v1/license-lease"

    @Volatile
    private var instance: Licensing? = null

    fun get(ctx: Context): Licensing =
        instance ?: synchronized(this) { instance ?: create(ctx.applicationContext).also { instance = it } }

    private fun create(app: Context): Licensing {
        val url = BackendConfig.SUPABASE_URL
        val anon = BackendConfig.SUPABASE_ANON_KEY
        return Licensing(
            storage = KeystoreLicenseStorage(app),
            publicKey = BuildConfig.LICENSE_PUBLIC_KEY,
            serials = DjiSerials,
            send = { body ->
                when (val t = SessionManager.freshToken(app, url, anon)) {
                    is SessionManager.Token.Valid -> LicenseClient.post(url + FUNCTION_PATH, anon, t.value, body)
                    else -> blocked(t)!!
                }
            },
            clock = ::utcNowIso,
            preflight = { blocked(SessionManager.freshToken(app, url, anon)) },
        )
    }

    /** `null` si el token sirve; si no, lo que daría el envío. */
    private fun blocked(t: SessionManager.Token): SyncResult? = when (t) {
        is SessionManager.Token.Valid -> null
        is SessionManager.Token.Offline -> SyncResult.Offline
        SessionManager.Token.LoginRequired -> SyncResult.Failed("unauthorized", 401)
    }
}

/** Ahora en ISO-8601 UTC con `Z` (sin `java.time`, que pide API 26). */
internal fun utcNowIso(): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
