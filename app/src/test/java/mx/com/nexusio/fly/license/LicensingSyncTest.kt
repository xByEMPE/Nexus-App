package mx.com.nexusio.fly.license

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

class LicensingSyncTest {

    private val project = "20000000-0000-4000-8000-000000000001"
    private val at = "2026-12-12T12:00:00Z"
    private val key = Ed25519PrivateKeyParameters(SecureRandom())
    private val publicKey = b64(key.generatePublicKey().encoded)

    private fun t(n: Int) = "00000000-0000-4000-8000-%012d".format(n)
    private fun leaseId(n: Int) = "30000000-0000-4000-8000-%012d".format(n)
    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private val uuidRe = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    private class InMemoryStorage(initial: JSONObject? = null) : LicenseStorage {
        var state: JSONObject? = initial
        var saves = 0
        override fun load(): JSONObject? = state?.let { JSONObject(it.toString()) }
        override fun save(state: JSONObject) {
            this.state = JSONObject(state.toString())
            saves++
        }
    }

    private class FakeSerials(var rc: String? = "RC-1", var aircraft: String? = "AC-1") : RcSerialSource {
        override fun rcSerial() = rc
        override fun aircraftSerial() = aircraft
    }

    /** Servidor falso: registra los cuerpos y, si no hay respuesta en cola, firma un lote nuevo para el RC pedido. */
    private inner class FakeServer {
        val bodies = mutableListOf<JSONObject>()
        val queued = ArrayDeque<(JSONObject) -> SyncResult>()
        var permits = 2
        var pkg = "b_integral"
        var signingKey = key
        private var n = 0

        fun send(body: JSONObject): SyncResult {
            bodies += JSONObject(body.toString())
            return queued.removeFirstOrNull()?.invoke(body) ?: ok(body)
        }

        fun ok(body: JSONObject, k: Ed25519PrivateKeyParameters = signingKey): SyncResult {
            n++
            val o = JSONObject()
                .put("v", 1)
                .put("kid", "test")
                .put("lease_id", leaseId(n))
                .put("license_id", "lic-1")
                .put("project_id", body.getString("project_id"))
                .put("package", pkg)
                .put("rc_serial", body.getString("rc_serial"))
                .put("install_id", body.getString("install_id"))
                .put("permits", permits)
                .put("machines_total", 20)
                .put("machines_held", 0)
                .put("machines_confirmed", 3)
                .put("available", 10)
                .put("held", JSONArray())
                .put("issued_at", "2026-12-12T12:00:%02dZ".format(n))
            val bytes = o.toString().toByteArray(Charsets.UTF_8)
            val s = Ed25519Signer().apply { init(true, k); update(bytes, 0, bytes.size) }
            return SyncResult.Ok(SignedLease("test", b64(bytes), b64(s.generateSignature())))
        }
    }

    private val storage = InMemoryStorage()
    private val serials = FakeSerials()
    private val server = FakeServer()
    private var preflight: SyncResult? = null

    private fun licensing(st: LicenseStorage = storage) =
        Licensing(st, publicKey, serials, server::send, { at }, preflight = { preflight })

    private fun savedLedger(): LicenseLedger {
        val ledgers = storage.state!!.getJSONObject("ledgers")
        return LicenseLedger.fromJson(ledgers.getJSONObject(project), project, publicKey)
    }

    private fun report(body: JSONObject): JSONObject? = body.opt("report") as? JSONObject

    @Test
    fun sync_persistsReportedFlagBeforeSending() {
        val lic = licensing()
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertEquals(StartDecision.Allowed, lic.onMissionStart(project, t(1), "one_stop"))

        server.queued += { SyncResult.Offline }
        assertEquals(SyncOutcome.OFFLINE, lic.sync(project))

        val saved = savedLedger()
        assertTrue(saved.isReported())
        assertEquals(1, saved.events().size)
        assertEquals(leaseId(1), report(server.bodies.last())!!.getString("lease_id"))
    }

    @Test
    fun sync_sendThrows_reportedFlagAlreadySaved() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        server.queued += { throw IllegalStateException("boom") }
        assertEquals(SyncOutcome.FAILED, lic.sync(project))

        assertTrue(savedLedger().isReported())
        assertEquals(1, savedLedger().events().size)
    }

    @Test
    fun sync_sendsInstallIdAndRcFromConnectedRc() {
        val lic = licensing()
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))

        assertEquals(1, server.bodies.size)
        val body = server.bodies.single()
        assertEquals(project, body.getString("project_id"))
        assertEquals("RC-1", body.getString("rc_serial"))
        assertEquals(storage.state!!.getString("install_id"), body.getString("install_id"))
        assertEquals(lic.installId(), body.getString("install_id"))
        assertFalse(body.has("report"))
    }

    @Test
    fun sync_noRc_usesLeaseRc_orSkips() {
        serials.rc = null
        val lic = licensing()
        assertEquals(SyncOutcome.NO_RC, lic.sync(project))
        assertTrue(server.bodies.isEmpty())

        serials.rc = "RC-1"
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")
        serials.rc = null
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))

        assertEquals(2, server.bodies.size)
        val body = server.bodies.last()
        assertEquals("RC-1", body.getString("rc_serial"))
        assertEquals(1, report(body)!!.getJSONArray("events").length())
    }

    @Test
    fun sync_refusedClearsLeaseAndAcksJournal() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        server.queued += { SyncResult.Refused("license_inactive") }
        assertEquals(SyncOutcome.REFUSED, lic.sync(project))

        val saved = savedLedger()
        assertTrue(saved.events().isEmpty())
        assertNull(saved.lease())
        assertEquals("license_inactive", lic.status(project)!!.lastRefusal)
        assertEquals(StartDecision.Denied(DenyReason.NO_LEASE), lic.checkStart(project, t(2), "one_stop"))
        // Persistido: otra instancia sobre el mismo almacén lo sigue explicando.
        assertEquals("license_inactive", licensing().status(project)!!.lastRefusal)
    }

    @Test
    fun installId_newWhenStorageEmpty() {
        val lic = licensing()
        val id = lic.installId()
        assertTrue(uuidRe.matches(id))
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")
        lic.sync(project)
        assertEquals(listOf(id, id), server.bodies.map { it.getString("install_id") })
        assertEquals(id, licensing().installId())

        assertNotEquals(id, licensing(InMemoryStorage()).installId())
    }

    @Test
    fun sync_lowPermits_sendsReloadReportOnlyOnce() {
        server.permits = 1
        val lic = licensing()
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertEquals(1, server.bodies.size)

        // Lote adoptado con 1 permiso: la recarga (reporte vacío) se manda una vez, no cinco.
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertEquals(2, server.bodies.size)
        val r = report(server.bodies.last())!!
        assertEquals(leaseId(1), r.getString("lease_id"))
        assertEquals(0, r.getJSONArray("events").length())
        assertEquals(leaseId(2), savedLedger().lease()!!.leaseId)
        assertFalse(savedLedger().isReported())
    }

    @Test
    fun sync_withEvents_sendsReportAndAcks() {
        server.permits = 3
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")
        lic.onTurbineCompleted(project, t(1), "one_stop")

        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertEquals(2, server.bodies.size)
        assertEquals(2, report(server.bodies.last())!!.getJSONArray("events").length())
        assertTrue(savedLedger().events().isEmpty())
    }

    @Test
    fun sync_nothingToReport_stillAsksServer_withoutReportOrMark() {
        val lic = licensing()
        lic.sync(project)
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertEquals(2, server.bodies.size)
        assertNull(report(server.bodies.last()))
        assertFalse(savedLedger().isReported())
    }

    @Test
    fun sync_packageChangedOnServer_adoptsNewPackage() {
        val lic = licensing()
        lic.sync(project)
        assertEquals("b_integral", lic.status(project)!!.packageCode)

        server.pkg = "a_three_stop"
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertEquals("a_three_stop", lic.status(project)!!.packageCode)
        assertEquals(
            StartDecision.Denied(DenyReason.METHOD_NOT_IN_PACKAGE),
            lic.checkStart(project, t(1), LeasePayload.METHOD_ONE_STOP),
        )
    }

    @Test
    fun sync_controllerRevokedWithNothingToReport_clearsLease() {
        val lic = licensing()
        lic.sync(project)
        assertEquals(StartDecision.Allowed, lic.checkStart(project, t(1), LeasePayload.METHOD_THREE_STOP))

        server.queued += { SyncResult.Failed("controller_revoked", 409) }
        assertEquals(SyncOutcome.REFUSED, lic.sync(project))
        assertNull(savedLedger().lease())
        assertEquals("controller_revoked", lic.status(project)!!.lastRefusal)
        assertEquals(
            StartDecision.Denied(DenyReason.NO_LEASE),
            lic.checkStart(project, t(1), LeasePayload.METHOD_THREE_STOP),
        )
    }

    @Test
    fun sync_licenseGone_clearsLeaseKeepsJournal() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        server.queued += { SyncResult.Failed("license_missing", 404) }
        assertEquals(SyncOutcome.REFUSED, lic.sync(project))

        val saved = savedLedger()
        assertNull(saved.lease())
        assertEquals(1, saved.events().size)
        assertEquals(LicenseView("", 0, 0, 0, "license_missing"), lic.status(project))
    }

    @Test
    fun sync_leaseNotFound_dropsSentEventsAndLease_nextSyncRecovers() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        server.queued += { SyncResult.Failed("lease_not_found", 409) }
        assertEquals(SyncOutcome.FAILED, lic.sync(project))
        assertEquals(2, server.bodies.size)

        val saved = savedLedger()
        assertTrue(saved.events().isEmpty())
        assertNull(saved.lease())
        assertEquals("lease_not_found", lic.status(project)!!.lastRefusal)

        // La siguiente sincronización pide un lote nuevo, sin reporte, y vuelve a operar.
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertEquals(3, server.bodies.size)
        assertFalse(server.bodies.last().has("report"))
        assertEquals(leaseId(2), savedLedger().lease()!!.leaseId)
        assertNull(lic.status(project)!!.lastRefusal)
        assertEquals(StartDecision.Allowed, lic.checkStart(project, t(2), "one_stop"))
    }

    @Test
    fun sync_adoptRejected_isFailedAndKeepsJournal() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        val other = Ed25519PrivateKeyParameters(SecureRandom())
        server.queued += { body -> server.ok(body, other) }
        assertEquals(SyncOutcome.FAILED, lic.sync(project))

        assertEquals(2, server.bodies.size)
        val saved = savedLedger()
        assertEquals(1, saved.events().size)
        assertEquals(leaseId(1), saved.lease()!!.leaseId)
        assertEquals(LEASE_UNVERIFIED, lic.status(project)!!.lastRefusal)
    }

    @Test
    fun sync_transientFailure_changesNothing() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        server.queued += { SyncResult.Failed("internal_error", 500) }
        assertEquals(SyncOutcome.FAILED, lic.sync(project))
        assertNotNull(savedLedger().lease())
        assertEquals(1, savedLedger().events().size)
        assertNull(lic.status(project)!!.lastRefusal)
    }

    @Test
    fun sync_preflightBlocked_doesNotBuildReport() {
        server.permits = 1
        val lic = licensing()
        lic.sync(project)
        val saves = storage.saves

        preflight = SyncResult.Offline
        assertEquals(SyncOutcome.OFFLINE, lic.sync(project))
        preflight = SyncResult.Failed("unauthorized", 401)
        assertEquals(SyncOutcome.FAILED, lic.sync(project))

        assertEquals(1, server.bodies.size)
        assertEquals(saves, storage.saves)
        assertFalse(savedLedger().isReported())
        assertEquals(StartDecision.Allowed, lic.checkStart(project, t(1), "one_stop"))
    }

    // --- C1: sin red no se marca el lote como reportado ---

    @Test
    fun sync_preflightOffline_withEvents_leavesLeaseUsable() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        preflight = SyncResult.Offline
        assertEquals(SyncOutcome.OFFLINE, lic.sync(project))

        assertEquals(1, server.bodies.size)
        assertFalse(savedLedger().isReported())
        assertEquals(1, savedLedger().events().size)
        assertEquals(StartDecision.Allowed, lic.checkStart(project, t(2), "one_stop"))
    }

    @Test
    fun sync_notSent_restoresReportedMark_nextTurbineAllowed() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        server.queued += { SyncResult.NotSent }
        assertEquals(SyncOutcome.OFFLINE, lic.sync(project))

        val saved = savedLedger()
        assertFalse(saved.isReported())
        assertEquals(1, saved.events().size)
        assertEquals(leaseId(1), saved.lease()!!.leaseId)
        assertEquals(StartDecision.Allowed, lic.checkStart(project, t(2), "one_stop"))
        assertEquals(StartDecision.Allowed, lic.onMissionStart(project, t(2), "one_stop"))
        // Otra instancia sobre el mismo almacén tampoco lo ve reportado.
        assertFalse(savedLedger().isReported())
        assertEquals(2, savedLedger().events().size)
    }

    @Test
    fun sync_notSent_afterAnEarlierPostWriteFailure_keepsTheMark() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        server.queued += { SyncResult.Offline }
        assertEquals(SyncOutcome.OFFLINE, lic.sync(project))
        server.queued += { SyncResult.NotSent }
        assertEquals(SyncOutcome.OFFLINE, lic.sync(project))

        assertTrue(savedLedger().isReported())
        assertEquals(StartDecision.Denied(DenyReason.NEEDS_SYNC), lic.checkStart(project, t(2), "one_stop"))
    }

    @Test
    fun sync_postWriteFailure_keepsReportedMark() {
        val lic = licensing()
        lic.sync(project)
        lic.onMissionStart(project, t(1), "one_stop")

        server.queued += { SyncResult.Offline }
        assertEquals(SyncOutcome.OFFLINE, lic.sync(project))

        assertTrue(savedLedger().isReported())
        assertEquals(1, savedLedger().events().size)
        assertEquals(StartDecision.Denied(DenyReason.NEEDS_SYNC), lic.checkStart(project, t(2), "one_stop"))
    }

    @Test
    fun sync_preflightNotSent_isOfflineWithoutSending() {
        val lic = licensing()
        lic.sync(project)
        preflight = SyncResult.NotSent
        assertEquals(SyncOutcome.OFFLINE, lic.sync(project))
        assertEquals(1, server.bodies.size)
    }

    // --- I3: lote que no verifica ---

    @Test
    fun sync_unverifiableLease_recordsLeaseUnverified() {
        val other = Ed25519PrivateKeyParameters(SecureRandom())
        server.queued += { body -> server.ok(body, other) }
        val lic = licensing()
        assertEquals(SyncOutcome.FAILED, lic.sync(project))

        assertEquals(LicenseView("", 0, 0, 0, LEASE_UNVERIFIED), lic.status(project))
        assertEquals(LEASE_UNVERIFIED, licensing().status(project)!!.lastRefusal)
        assertEquals(
            "No se pudo verificar la licencia. Actualiza la app o avisa a soporte.",
            LicenseMessages.statusLine(lic.status(project), offline = false)
        )

        // Un lote que sí verifica lo limpia.
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertNull(lic.status(project)!!.lastRefusal)
    }

    @Test
    fun sync_verifiedButForeignLease_isFailedWithoutUnverifiedRefusal() {
        server.queued += { body -> server.ok(JSONObject(body.toString()).put("install_id", t(99))) }
        val lic = licensing()
        assertEquals(SyncOutcome.FAILED, lic.sync(project))
        assertNull(lic.status(project))
    }

    @Test
    fun blankPublicKey_statusExplainsWithoutNetwork_andSyncDoesNotCall() {
        val lic = Licensing(storage, "  ", serials, server::send, { at }, preflight = { preflight })
        assertEquals(LicenseView("", 0, 0, 0, LEASE_UNVERIFIED), lic.status(project))
        assertEquals(SyncOutcome.FAILED, lic.sync(project))
        assertTrue(server.bodies.isEmpty())
    }

    @Test
    fun sync_success_clearsLastRefusal() {
        val lic = licensing()
        server.queued += { SyncResult.Refused("controller_limit") }
        assertEquals(SyncOutcome.REFUSED, lic.sync(project))
        assertEquals("controller_limit", lic.status(project)!!.lastRefusal)

        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertNull(lic.status(project)!!.lastRefusal)
        assertNull(licensing().status(project)!!.lastRefusal)
    }

    @Test
    fun sync_otherRcConnected_requestsLeaseForIt() {
        val lic = licensing()
        lic.sync(project)
        serials.rc = "RC-2"
        assertEquals(StartDecision.Denied(DenyReason.WRONG_RC), lic.checkStart(project, t(1), "one_stop"))

        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
        assertEquals("RC-2", server.bodies.last().getString("rc_serial"))
        assertEquals(StartDecision.Allowed, lic.checkStart(project, t(1), "one_stop"))
    }

    @Test
    fun onMissionStart_recordsEventAndPersists() {
        val lic = licensing()
        lic.sync(project)
        assertEquals(StartDecision.Allowed, lic.onMissionStart(project, t(1), "one_stop"))

        val e = savedLedger().events().single()
        assertEquals(t(1), e.assetId)
        assertEquals(LedgerEvent.RESERVED, e.type)
        assertEquals(at, e.at)
        assertEquals("AC-1", e.aircraftSerial)
        assertTrue(uuidRe.matches(e.clientEventId))
        assertEquals(1, savedLedger().freePermits())
        // Otra instancia sobre el mismo almacén ve la turbina tomada.
        assertEquals(StartDecision.Allowed, licensing().checkStart(project, t(1), "one_stop"))
    }

    @Test
    fun onMissionStart_deniedDoesNotRecord() {
        val lic = licensing()
        assertEquals(StartDecision.Denied(DenyReason.NO_LEASE), lic.onMissionStart(project, t(1), "one_stop"))
        lic.sync(project)
        serials.rc = null
        assertEquals(StartDecision.Denied(DenyReason.RC_NOT_CONNECTED), lic.onMissionStart(project, t(1), "one_stop"))
        assertEquals(StartDecision.Denied(DenyReason.RC_NOT_CONNECTED), lic.checkStart(project, t(1), "one_stop"))
        assertTrue(savedLedger().events().isEmpty())
    }

    @Test
    fun status_reflectsLease() {
        val lic = licensing()
        assertNull(lic.status(project))
        lic.sync(project)
        assertEquals(LicenseView("b_integral", 3, 20, 2, null), lic.status(project))
    }

    @Test
    fun corruptStoredState_startsFresh() {
        val st = InMemoryStorage(JSONObject().put("install_id", "not-a-uuid").put("ledgers", "x"))
        val lic = licensing(st)
        assertTrue(uuidRe.matches(lic.installId()))
        assertNull(lic.status(project))
        assertEquals(SyncOutcome.SYNCED, lic.sync(project))
    }
}
