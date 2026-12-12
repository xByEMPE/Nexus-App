package mx.com.nexusio.fly.license

import org.json.JSONArray
import org.json.JSONObject

/** Un uso registrado en la bitácora. Guarda el `lease_id` del lote con el que se creó. */
data class LedgerEvent(
    val clientEventId: String,
    val leaseId: String,
    val assetId: String,
    val type: String, // "reserved" | "completed"
    val method: String, // "three_stop" | "one_stop"
    val at: String,
    val aircraftSerial: String?,
) {
    /** Forma de un evento en el reporte de la Edge Function (sin `lease_id`, que va en el reporte). */
    fun toReportJson(): JSONObject = JSONObject()
        .put("client_event_id", clientEventId)
        .put("asset_id", assetId)
        .put("type", type)
        .put("method", method)
        .put("at", at)
        .put("aircraft_serial", aircraftSerial ?: JSONObject.NULL)

    internal fun toStateJson(): JSONObject = toReportJson().put("lease_id", leaseId)

    companion object {
        const val RESERVED = "reserved"
        const val COMPLETED = "completed"

        /** Tope de `aircraft_serial` en `license_sync`. */
        const val MAX_SERIAL_CHARS = 128

        private val UUID_RE = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

        internal fun isUuid(s: String) = UUID_RE.matches(s)

        /**
         * `license_sync` rechaza el reporte ENTERO (`report_invalid`) si un solo evento trae un id que no es UUID,
         * un método desconocido, una fecha ilegible o un serial de más de 128 caracteres; como la bitácora se
         * reenvía hasta que el servidor la acuse, ese evento trabaría la licencia del proyecto para siempre.
         * Por eso nada entra a la bitácora sin pasar por aquí.
         */
        internal fun isReportable(clientEventId: String, assetId: String, method: String, at: String): Boolean =
            isUuid(clientEventId) && isUuid(assetId) &&
                (method == LeasePayload.METHOD_THREE_STOP || method == LeasePayload.METHOD_ONE_STOP) &&
                IsoTime.parseMicros(at) != null

        /** Serial vacío → `null`; largo → recortado a 128 (sin partir un par sustituto). */
        internal fun cleanSerial(serial: String?): String? {
            if (serial.isNullOrBlank()) return null
            if (serial.length <= MAX_SERIAL_CHARS) return serial
            val cut = serial.take(MAX_SERIAL_CHARS)
            return if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut
        }

        /** Evento guardado; `null` si está incompleto o no se podría reportar (se descarta al cargar). */
        internal fun fromStateJson(o: JSONObject): LedgerEvent? {
            fun s(k: String) = (o.opt(k) as? String)?.takeIf { it.isNotEmpty() }
            val e = LedgerEvent(
                clientEventId = s("client_event_id") ?: return null,
                leaseId = s("lease_id") ?: return null,
                assetId = s("asset_id") ?: return null,
                type = s("type")?.takeIf { it == RESERVED || it == COMPLETED } ?: return null,
                method = s("method") ?: return null,
                at = s("at") ?: return null,
                aircraftSerial = cleanSerial(o.opt("aircraft_serial") as? String),
            )
            return e.takeIf { isReportable(it.clientEventId, it.assetId, it.method, it.at) }
        }
    }
}

/** Reporte de la bitácora de un lote: `{ lease_id, events: [...] }`, el cuerpo `report` de `license-lease`. */
data class Report(val leaseId: String, val events: List<LedgerEvent>) {
    fun toJson(): JSONObject = JSONObject()
        .put("lease_id", leaseId)
        .put("events", JSONArray().apply { events.forEach { put(it.toReportJson()) } })
}

enum class DenyReason {
    NO_LEASE, METHOD_NOT_IN_PACKAGE, RC_NOT_CONNECTED, WRONG_RC, NEEDS_SYNC, NO_PERMITS,

    /** Error de programación: el evento no se podría reportar (id no UUID, fecha ilegible). Ver [LedgerEvent.isReportable]. */
    INVALID_EVENT,
}

sealed interface StartDecision {
    object Allowed : StartDecision {
        override fun toString() = "Allowed"
    }

    data class Denied(val reason: DenyReason) : StartDecision
}

/**
 * Reglas puras de licencia de UN proyecto: si se puede empezar una turbina sin red, la bitácora de usos
 * (reserved/completed) pendiente de reportar, el armado del reporte y la adopción del lote que responde el servidor.
 *
 * - Un lote cuyo reporte ya se armó queda **reportado**: no se gasta en turbinas nuevas (haya llegado o no la
 *   respuesta); las turbinas ya tomadas se siguen volando. Solo si el reporte seguro no salió se quita la marca
 *   ([restoreReported]).
 * - Los eventos solo salen de la bitácora cuando el servidor acusa el reporte que los llevaba ([adopt] o
 *   [acknowledgeRefused]); mientras tanto [buildReport] los vuelve a mandar (el servidor deduplica por
 *   `client_event_id`).
 * - Una reserva local gasta un permiso del lote con el que se hizo hasta que el servidor la acusa; desde ahí
 *   la cubre `held` del lote nuevo.
 *
 * No es seguro para hilos: quien lo usa (Licensing) serializa el acceso.
 */
class LicenseLedger(val projectId: String, private val publicKey: String) {

    private var signed: SignedLease? = null
    private var payload: LeasePayload? = null
    private var reportedLeaseId: String? = null
    private val journal = mutableListOf<LedgerEvent>()

    /** asset_id → lease_id de las turbinas reservadas aquí que el servidor aún no acusa. */
    private val reservations = LinkedHashMap<String, String>()

    /** Lote vigente, verificado. */
    fun lease(): LeasePayload? = payload

    /** Eventos pendientes de acuse, en orden. */
    fun events(): List<LedgerEvent> = journal.toList()

    /** El reporte del lote vigente ya se armó (y quizá se envió): no se gasta en turbinas nuevas. */
    fun isReported(): Boolean = payload != null && payload?.leaseId == reportedLeaseId

    /** La marca de reportado tal como está (el `lease_id` marcado o `null`), para [restoreReported]. */
    internal fun reportedMark(): String? = reportedLeaseId

    /**
     * El reporte que armó [buildReport] seguro no salió (sin red antes de enviar): la marca vuelve a [previous],
     * su valor antes de armarlo. Una marca anterior se conserva: ese reporte quizá sí llegó. Los eventos no se tocan.
     */
    fun restoreReported(previous: String?) {
        reportedLeaseId = previous
    }

    fun freePermits(): Int {
        val l = payload ?: return 0
        val used = reservations.count { (asset, leaseId) -> leaseId == l.leaseId && asset !in l.held }
        return (l.permits - used).coerceAtLeast(0)
    }

    fun isHeld(assetId: String): Boolean = payload?.held?.containsKey(assetId) == true || assetId in reservations

    fun canStart(assetId: String, method: String, rcSerial: String?): StartDecision {
        val l = payload ?: return StartDecision.Denied(DenyReason.NO_LEASE)
        if (!l.allows(method)) return StartDecision.Denied(DenyReason.METHOD_NOT_IN_PACKAGE)
        if (rcSerial == null) return StartDecision.Denied(DenyReason.RC_NOT_CONNECTED)
        if (rcSerial != l.rcSerial) return StartDecision.Denied(DenyReason.WRONG_RC)
        if (isHeld(assetId)) return StartDecision.Allowed
        if (isReported()) return StartDecision.Denied(DenyReason.NEEDS_SYNC)
        if (freePermits() > 0) return StartDecision.Allowed
        return StartDecision.Denied(DenyReason.NO_PERMITS)
    }

    /**
     * Al empezar una turbina: si está permitido y es nueva, la reserva y agrega el evento `reserved`.
     * Si el evento no se podría reportar (ids no UUID, fecha ilegible), no registra nada y da `INVALID_EVENT`;
     * una turbina ya tomada no agrega evento, así que no se valida y sigue `Allowed`.
     */
    fun recordReserved(
        assetId: String,
        method: String,
        rcSerial: String?,
        aircraftSerial: String?,
        atIso: String,
        eventId: String,
    ): StartDecision {
        val decision = canStart(assetId, method, rcSerial)
        if (decision != StartDecision.Allowed || isHeld(assetId)) return decision
        if (!LedgerEvent.isReportable(eventId, assetId, method, atIso)) return StartDecision.Denied(DenyReason.INVALID_EVENT)
        val leaseId = payload!!.leaseId
        journal += LedgerEvent(
            eventId, leaseId, assetId, LedgerEvent.RESERVED, method, atIso, LedgerEvent.cleanSerial(aircraftSerial)
        )
        reservations[assetId] = leaseId
        return decision
    }

    /**
     * Al terminar una turbina: agrega `completed` una sola vez por turbina y lote, salvo que el servidor ya la
     * tenga como `completed`/`confirmed`. Sin lote no hay `lease_id` con qué reportarlo y no registra nada.
     * Tampoco registra un evento que no se podría reportar (ids no UUID, método desconocido, fecha ilegible).
     * Devuelve `true` si agregó el evento.
     */
    fun recordCompleted(assetId: String, method: String, aircraftSerial: String?, atIso: String, eventId: String): Boolean {
        val l = payload ?: return false
        if (!LedgerEvent.isReportable(eventId, assetId, method, atIso)) return false
        val serverState = l.held[assetId]
        if (serverState == LedgerEvent.COMPLETED || serverState == "confirmed") return false
        if (journal.any { it.type == LedgerEvent.COMPLETED && it.assetId == assetId && it.leaseId == l.leaseId }) return false
        journal += LedgerEvent(
            eventId, l.leaseId, assetId, LedgerEvent.COMPLETED, method, atIso, LedgerEvent.cleanSerial(aircraftSerial)
        )
        return true
    }

    /**
     * Lo que hay que mandar en la siguiente sincronización, o `null` si no hace falta.
     * - Primero los eventos de lotes anteriores al vigente, agrupados por el lote más antiguo de la bitácora.
     * - Después los del lote vigente; armar ese reporte lo marca **reportado**.
     * - Si el vigente ya estaba reportado o le queda ≤ 1 permiso libre, se manda aunque no tenga eventos
     *   (así se recarga, y una respuesta perdida se recupera reenviando).
     * No quita nada de la bitácora: eso lo hacen [adopt] y [acknowledgeRefused] con el reporte enviado.
     */
    fun buildReport(): Report? {
        val current = payload?.leaseId
        val olderLease = journal.firstOrNull { it.leaseId != current }?.leaseId
        if (olderLease != null) return Report(olderLease, pendingOf(olderLease))
        if (current == null) return null
        val events = pendingOf(current)
        if (events.isEmpty() && !isReported() && freePermits() > 1) return null
        reportedLeaseId = current
        return Report(current, events)
    }

    private fun pendingOf(leaseId: String): List<LedgerEvent> =
        journal.filter { it.leaseId == leaseId }.take(MAX_REPORT_EVENTS)

    /**
     * Adopta el lote de una respuesta 200. Si la firma no verifica, el payload no se entiende o el lote es de
     * otra instalación, otro control u otro proyecto: `false` y no cambia nada. También se rechaza (repetición
     * o error de quien llama):
     * - el lote vigente ya reportado: el servidor siempre cierra el lote que recibe en un reporte, así que una
     *   respuesta auténtica nunca lo trae, y adoptarlo devolvería permisos ya entregados;
     * - un lote del mismo control emitido antes que el vigente. El servidor tiene un solo lote abierto por
     *   control, así que no devuelve uno más viejo para el mismo control; sí puede devolver el mismo (igual
     *   `issued_at`) o, al volver a un control anterior, el lote abierto de ese control, más viejo que el
     *   vigente del otro: por eso el orden solo se compara dentro del mismo `rc_serial`.
     * Si no: acusa los eventos de [sentReport], suelta las reservas que esos eventos llevaban y reemplaza el
     * lote (sin marca de reportado).
     */
    fun adopt(lease: SignedLease, sentReport: Report?, installId: String, rcSerial: String): Boolean {
        val p = LeaseVerifier.verify(lease, publicKey) ?: return false
        if (p.installId != installId || p.rcSerial != rcSerial || p.projectId != projectId) return false
        if (isReported() && p.leaseId == reportedLeaseId) return false
        val cur = payload
        if (cur != null && cur.rcSerial == p.rcSerial) {
            val newAt = IsoTime.parseMicros(p.issuedAt) ?: return false
            val curAt = IsoTime.parseMicros(cur.issuedAt) ?: return false
            if (newAt < curAt) return false
        }
        acknowledge(sentReport)
        signed = lease
        payload = p
        reportedLeaseId = null
        return true
    }

    /** Respuesta 409 con reporte: el reporte sí se aplicó, pero ya no hay lote con qué empezar turbinas nuevas. */
    fun acknowledgeRefused(sentReport: Report?) {
        acknowledge(sentReport)
        clearLease()
    }

    /** Descarta el lote (la bitácora y las reservas pendientes se conservan para reportarlas). */
    fun clearLease() {
        signed = null
        payload = null
        reportedLeaseId = null
    }

    private fun acknowledge(sent: Report?) {
        if (sent == null) return
        val ids = sent.events.mapTo(HashSet()) { it.clientEventId }
        journal.removeAll { it.clientEventId in ids }
        sent.events
            .filter { it.type == LedgerEvent.RESERVED && reservations[it.assetId] == it.leaseId }
            .forEach { reservations.remove(it.assetId) }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("lease", signed?.toJson() ?: JSONObject.NULL)
        .put("reported_lease_id", reportedLeaseId ?: JSONObject.NULL)
        .put("events", JSONArray().apply { journal.forEach { put(it.toStateJson()) } })
        .put("reservations", JSONArray().apply {
            reservations.forEach { (asset, leaseId) -> put(JSONObject().put("asset_id", asset).put("lease_id", leaseId)) }
        })

    companion object {
        /** Tope de eventos por reporte que acepta `license_sync`. */
        const val MAX_REPORT_EVENTS = 500

        /**
         * Restaura el estado guardado. El lote se vuelve a verificar con [publicKey] y debe ser de [projectId]:
         * si no, se descarta (sin lote nadie empieza turbinas nuevas). Las entradas ilegibles se ignoran. Nunca lanza.
         */
        fun fromJson(o: JSONObject, projectId: String, publicKey: String): LicenseLedger {
            val ledger = LicenseLedger(projectId, publicKey)
            val signed = SignedLease.fromJson(o.opt("lease") as? JSONObject)
            val p = signed?.let { LeaseVerifier.verify(it, publicKey) }
            if (signed != null && p != null && p.projectId == projectId) {
                ledger.signed = signed
                ledger.payload = p
                ledger.reportedLeaseId = (o.opt("reported_lease_id") as? String)?.takeIf { it == p.leaseId }
            }
            (o.opt("events") as? JSONArray)?.let { arr ->
                for (i in 0 until arr.length()) {
                    (arr.opt(i) as? JSONObject)?.let(LedgerEvent::fromStateJson)?.let { ledger.journal += it }
                }
            }
            (o.opt("reservations") as? JSONArray)?.let { arr ->
                for (i in 0 until arr.length()) {
                    val r = arr.opt(i) as? JSONObject ?: continue
                    val asset = (r.opt("asset_id") as? String)?.takeIf { it.isNotEmpty() } ?: continue
                    val leaseId = (r.opt("lease_id") as? String)?.takeIf { it.isNotEmpty() } ?: continue
                    ledger.reservations[asset] = leaseId
                }
            }
            return ledger
        }
    }
}
