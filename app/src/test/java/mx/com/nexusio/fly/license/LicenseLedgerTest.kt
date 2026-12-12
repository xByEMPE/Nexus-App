package mx.com.nexusio.fly.license

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

class LicenseLedgerTest {

    private val project = "p-1"
    private val install = "i-1"
    private val rc = "RC-1"
    private val at = "2026-12-12T12:00:00Z"

    private val key = Ed25519PrivateKeyParameters(SecureRandom())
    private val publicKey = b64(key.generatePublicKey().encoded)

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun signRaw(json: String, k: Ed25519PrivateKeyParameters = key): SignedLease {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val s = Ed25519Signer().apply { init(true, k); update(bytes, 0, bytes.size) }
        return SignedLease("test", b64(bytes), b64(s.generateSignature()))
    }

    private fun lease(
        leaseId: String,
        permits: Int,
        pkg: String = "b_integral",
        held: Map<String, String> = emptyMap(),
        projectId: String = project,
        installId: String = install,
        rcSerial: String = rc,
        k: Ed25519PrivateKeyParameters = key,
    ): SignedLease {
        val o = JSONObject()
            .put("v", 1)
            .put("kid", "test")
            .put("lease_id", leaseId)
            .put("license_id", "lic-1")
            .put("project_id", projectId)
            .put("package", pkg)
            .put("rc_serial", rcSerial)
            .put("install_id", installId)
            .put("permits", permits)
            .put("machines_total", 20)
            .put("machines_held", held.size)
            .put("machines_confirmed", 0)
            .put("available", 10)
            .put("held", JSONArray().apply {
                held.forEach { (a, s) -> put(JSONObject().put("asset_id", a).put("state", s)) }
            })
            .put("issued_at", at)
        return signRaw(o.toString(), k)
    }

    private fun ledgerWith(l: SignedLease, projectId: String = project): LicenseLedger {
        val ledger = LicenseLedger(projectId, publicKey)
        assertTrue(ledger.adopt(l, null, install, rc))
        return ledger
    }

    private fun denied(r: DenyReason) = StartDecision.Denied(r)

    @Test
    fun noLease_denies() {
        val ledger = LicenseLedger(project, publicKey)
        assertNull(ledger.lease())
        assertEquals(0, ledger.freePermits())
        assertEquals(denied(DenyReason.NO_LEASE), ledger.canStart("T1", "one_stop", rc))
        assertEquals(denied(DenyReason.NO_LEASE), ledger.recordReserved("T1", "one_stop", rc, null, at, "e1"))
        assertTrue(ledger.events().isEmpty())
    }

    @Test
    fun methodOutsidePackage_denied() {
        val ledger = ledgerWith(lease("L1", 2, pkg = "a_three_stop"))
        assertEquals(denied(DenyReason.METHOD_NOT_IN_PACKAGE), ledger.canStart("T1", "one_stop", rc))
        assertEquals(StartDecision.Allowed, ledger.canStart("T1", "three_stop", rc))
    }

    @Test
    fun wrongOrMissingRc_denied() {
        val ledger = ledgerWith(lease("L1", 2))
        assertEquals(denied(DenyReason.RC_NOT_CONNECTED), ledger.canStart("T1", "one_stop", null))
        assertEquals(denied(DenyReason.WRONG_RC), ledger.canStart("T1", "one_stop", "RC-2"))
        assertEquals(denied(DenyReason.WRONG_RC), ledger.recordReserved("T1", "one_stop", "RC-2", null, at, "e1"))
        assertTrue(ledger.events().isEmpty())
        assertEquals(2, ledger.freePermits())
    }

    @Test
    fun newTurbine_consumesPermit() {
        val ledger = ledgerWith(lease("L1", 2))
        assertEquals(StartDecision.Allowed, ledger.recordReserved("T1", "one_stop", rc, "AC-1", at, "e1"))
        assertEquals(1, ledger.freePermits())
        assertEquals(
            listOf(LedgerEvent("e1", "L1", "T1", "reserved", "one_stop", at, "AC-1")),
            ledger.events()
        )
        assertTrue(ledger.isHeld("T1"))

        assertEquals(StartDecision.Allowed, ledger.recordReserved("T1", "one_stop", rc, "AC-1", at, "e1b"))
        assertEquals(1, ledger.freePermits())
        assertEquals(1, ledger.events().size)
    }

    @Test
    fun heldTurbine_alwaysAllowed() {
        val ledger = ledgerWith(lease("L1", 0, held = mapOf("T9" to "reserved")))
        assertTrue(ledger.isHeld("T9"))
        assertEquals(StartDecision.Allowed, ledger.canStart("T9", "one_stop", rc))
        assertEquals(StartDecision.Allowed, ledger.recordReserved("T9", "one_stop", rc, null, at, "e1"))
        assertTrue(ledger.events().isEmpty())
        assertEquals(0, ledger.freePermits())
        assertEquals(denied(DenyReason.NO_PERMITS), ledger.canStart("T1", "one_stop", rc))
    }

    @Test
    fun noPermits_denied() {
        val ledger = ledgerWith(lease("L1", 1))
        assertEquals(StartDecision.Allowed, ledger.recordReserved("T1", "one_stop", rc, null, at, "e1"))
        assertEquals(0, ledger.freePermits())
        assertEquals(denied(DenyReason.NO_PERMITS), ledger.canStart("T2", "one_stop", rc))
        assertEquals(denied(DenyReason.NO_PERMITS), ledger.recordReserved("T2", "one_stop", rc, null, at, "e2"))
        assertEquals(1, ledger.events().size)
    }

    @Test
    fun ledger_reportedLeaseBlocksNewTurbines() {
        val ledger = ledgerWith(lease("L1", 5))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        assertFalse(ledger.isReported())
        val report = ledger.buildReport()
        assertEquals("L1", report!!.leaseId)
        assertTrue(ledger.isReported())
        assertEquals(denied(DenyReason.NEEDS_SYNC), ledger.canStart("T2", "one_stop", rc))
        assertEquals(denied(DenyReason.NEEDS_SYNC), ledger.recordReserved("T2", "one_stop", rc, null, at, "e2"))
        assertEquals(StartDecision.Allowed, ledger.canStart("T1", "one_stop", rc))
        // Sin respuesta, el siguiente reporte vuelve a mandar lo mismo (no se pierde nada)
        assertEquals(report, ledger.buildReport())
    }

    @Test
    fun adopt_acksSentEventsOnly() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        val sent = ledger.buildReport()!!
        assertEquals(listOf("e1"), sent.events.map { it.clientEventId })
        assertTrue(ledger.recordCompleted("T1", "one_stop", null, at, "e2"))

        assertTrue(ledger.adopt(lease("L2", 2, held = mapOf("T1" to "reserved")), sent, install, rc))
        assertEquals("L2", ledger.lease()!!.leaseId)
        assertFalse(ledger.isReported())
        assertEquals(listOf("e2"), ledger.events().map { it.clientEventId })
        assertEquals("L1", ledger.events().single().leaseId)
        // La reserva local ya enviada se suelta: la cubre `held` y no gasta del lote nuevo
        assertTrue(ledger.isHeld("T1"))
        assertEquals(2, ledger.freePermits())
        assertEquals(StartDecision.Allowed, ledger.canStart("T2", "one_stop", rc))

        val next = ledger.buildReport()!!
        assertEquals("L1", next.leaseId)
        assertEquals(listOf("e2"), next.events.map { it.clientEventId })
        // Era el lote viejo: el vigente no queda reportado
        assertFalse(ledger.isReported())
    }

    @Test
    fun adopt_keepsUnsentReservations() {
        // Un evento de un lote viejo se reporta primero; el servidor devuelve el mismo lote abierto.
        val ledger = ledgerWith(lease("L1", 3))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        val sent1 = ledger.buildReport()!!
        ledger.recordCompleted("T1", "one_stop", null, at, "e2")
        assertTrue(ledger.adopt(lease("L2", 3, held = mapOf("T1" to "reserved")), sent1, install, rc))
        ledger.recordReserved("T2", "one_stop", rc, null, at, "e3")
        assertEquals(2, ledger.freePermits())

        val older = ledger.buildReport()!!
        assertEquals(Report("L1", listOf(ledger.events()[0])), older)
        assertTrue(ledger.adopt(lease("L2", 3, held = mapOf("T1" to "confirmed")), older, install, rc))
        assertEquals(listOf("e3"), ledger.events().map { it.clientEventId })
        assertTrue(ledger.isHeld("T2"))
        assertEquals(2, ledger.freePermits())

        val current = ledger.buildReport()!!
        assertEquals("L2", current.leaseId)
        assertEquals(listOf("e3"), current.events.map { it.clientEventId })
        assertTrue(ledger.isReported())
    }

    @Test
    fun adopt_rejectsForeignLease() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        val sent = ledger.buildReport()!!
        val before = ledger.toJson().toString()

        val other = Ed25519PrivateKeyParameters(SecureRandom())
        assertFalse(ledger.adopt(lease("L2", 5, installId = "i-2"), sent, install, rc))
        assertFalse(ledger.adopt(lease("L2", 5, k = other), sent, install, rc))
        assertFalse(ledger.adopt(lease("L2", 5, rcSerial = "RC-2"), sent, install, rc))
        assertFalse(ledger.adopt(lease("L2", 5).copy(sig = "%%"), sent, install, rc))
        assertFalse(ledger.adopt(signRaw("no json"), sent, install, rc))
        assertFalse(ledger.adopt(signRaw("{\"lease_id\":\"L2\"}"), sent, install, rc))

        assertEquals(before, ledger.toJson().toString())
        assertEquals("L1", ledger.lease()!!.leaseId)
        assertTrue(ledger.isReported())
        assertEquals(1, ledger.events().size)
    }

    @Test
    fun refused_acksAndClearsLease() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        val sent = ledger.buildReport()
        ledger.acknowledgeRefused(sent)
        assertTrue(ledger.events().isEmpty())
        assertNull(ledger.lease())
        assertFalse(ledger.isHeld("T1"))
        assertNull(ledger.buildReport())
        assertEquals(denied(DenyReason.NO_LEASE), ledger.canStart("T1", "one_stop", rc))
    }

    @Test
    fun refused_keepsEventsNotSent() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        val sent = ledger.buildReport()
        ledger.recordCompleted("T1", "one_stop", null, at, "e2")
        ledger.acknowledgeRefused(sent)
        assertNull(ledger.lease())
        assertEquals(Report("L1", ledger.events()), ledger.buildReport())
        assertEquals(listOf("e2"), ledger.events().map { it.clientEventId })
    }

    @Test
    fun clearLease_keepsJournal() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        ledger.clearLease()
        assertNull(ledger.lease())
        assertFalse(ledger.isReported())
        assertEquals(1, ledger.events().size)
        assertEquals("L1", ledger.buildReport()!!.leaseId)
    }

    @Test
    fun reloadThreshold_buildsEmptyReport() {
        val one = ledgerWith(lease("L1", 1))
        assertEquals(Report("L1", emptyList()), one.buildReport())
        assertTrue(one.isReported())

        val two = ledgerWith(lease("L1", 2))
        assertNull(two.buildReport())
        assertFalse(two.isReported())
    }

    @Test
    fun reportedLease_withoutEvents_resendsEmptyReport() {
        // Lote de 5 ya reportado y sin eventos pendientes (p. ej. la respuesta se perdió)
        val state = ledgerWith(lease("L1", 5)).toJson().put("reported_lease_id", "L1")
        val ledger = LicenseLedger.fromJson(state, project, publicKey)
        assertTrue(ledger.isReported())
        assertEquals(5, ledger.freePermits())
        assertEquals(Report("L1", emptyList()), ledger.buildReport())
        assertEquals(Report("L1", emptyList()), ledger.buildReport())
    }

    @Test
    fun recordCompleted_oncePerTurbineAndLease() {
        val ledger = ledgerWith(lease("L1", 3, held = mapOf("T8" to "completed", "T9" to "confirmed", "T7" to "reserved")))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        assertTrue(ledger.recordCompleted("T1", "one_stop", "AC-1", at, "e2"))
        assertFalse(ledger.recordCompleted("T1", "one_stop", "AC-1", at, "e3"))
        assertFalse(ledger.recordCompleted("T8", "one_stop", null, at, "e4"))
        assertFalse(ledger.recordCompleted("T9", "one_stop", null, at, "e5"))
        assertTrue(ledger.recordCompleted("T7", "one_stop", null, at, "e6"))
        assertEquals(listOf("e1", "e2", "e6"), ledger.events().map { it.clientEventId })
        assertEquals(LedgerEvent("e2", "L1", "T1", "completed", "one_stop", at, "AC-1"), ledger.events()[1])
        // Sin lote no hay con qué reportarlo
        ledger.clearLease()
        assertFalse(ledger.recordCompleted("T2", "one_stop", null, at, "e7"))
    }

    @Test
    fun freePermits_neverNegative() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        ledger.recordReserved("T2", "one_stop", rc, null, at, "e2")
        // El mismo lote vuelve con menos permisos (sin reporte): las reservas siguen pendientes
        assertTrue(ledger.adopt(lease("L1", 1), null, install, rc))
        assertEquals(0, ledger.freePermits())
        assertEquals(denied(DenyReason.NO_PERMITS), ledger.canStart("T3", "one_stop", rc))
    }

    @Test
    fun report_jsonMatchesEdgeFunctionContract() {
        val r = Report(
            "L1",
            listOf(
                LedgerEvent("e1", "L1", "T1", "reserved", "one_stop", at, "AC-1"),
                LedgerEvent("e2", "L1", "T1", "completed", "three_stop", at, null),
            )
        )
        val o = r.toJson()
        assertEquals(setOf("lease_id", "events"), o.keySet())
        assertEquals("L1", o.getString("lease_id"))
        val evs = o.getJSONArray("events")
        assertEquals(2, evs.length())
        val e1 = evs.getJSONObject(0)
        assertEquals(setOf("client_event_id", "asset_id", "type", "method", "at", "aircraft_serial"), e1.keySet())
        assertEquals("e1", e1.getString("client_event_id"))
        assertEquals("T1", e1.getString("asset_id"))
        assertEquals("reserved", e1.getString("type"))
        assertEquals("one_stop", e1.getString("method"))
        assertEquals(at, e1.getString("at"))
        assertEquals("AC-1", e1.getString("aircraft_serial"))
        val e2 = evs.getJSONObject(1)
        assertTrue(e2.has("aircraft_serial"))
        assertTrue(e2.isNull("aircraft_serial"))
    }

    @Test
    fun buildReport_capsAtServerLimit() {
        val ledger = ledgerWith(lease("L1", 600))
        repeat(501) { ledger.recordReserved("T$it", "one_stop", rc, null, at, "e$it") }
        val r = ledger.buildReport()!!
        assertEquals(500, r.events.size)
        assertEquals("e0", r.events.first().clientEventId)
    }

    @Test
    fun ledger_roundTripsJson() {
        val ledger = ledgerWith(lease("L1", 3, held = mapOf("T9" to "completed")))
        ledger.recordReserved("T1", "one_stop", rc, "AC-1", at, "e1")
        ledger.recordCompleted("T1", "one_stop", null, at, "e2")
        ledger.buildReport()

        val copy = LicenseLedger.fromJson(ledger.toJson(), project, publicKey)
        assertEquals(ledger.lease(), copy.lease())
        assertEquals(ledger.events(), copy.events())
        assertTrue(copy.isReported())
        assertTrue(copy.isHeld("T1"))
        assertTrue(copy.isHeld("T9"))
        assertEquals(2, copy.freePermits())
        assertEquals(denied(DenyReason.NEEDS_SYNC), copy.canStart("T2", "one_stop", rc))
        assertEquals(ledger.toJson().toString(), copy.toJson().toString())
        // Y sobrevive a texto (como lo guarda LicenseStore)
        val again = LicenseLedger.fromJson(JSONObject(ledger.toJson().toString()), project, publicKey)
        assertEquals(ledger.events(), again.events())
        assertEquals(ledger.lease(), again.lease())
    }

    @Test
    fun fromJson_dropsLeaseThatDoesNotVerify() {
        val ledger = ledgerWith(lease("L1", 3))
        ledger.recordReserved("T1", "one_stop", rc, null, at, "e1")
        val state = ledger.toJson()

        val otherKey = b64(Ed25519PrivateKeyParameters(SecureRandom()).generatePublicKey().encoded)
        val wrongKey = LicenseLedger.fromJson(JSONObject(state.toString()), project, otherKey)
        assertNull(wrongKey.lease())
        assertEquals(1, wrongKey.events().size)

        val wrongProject = LicenseLedger.fromJson(JSONObject(state.toString()), "p-2", publicKey)
        assertNull(wrongProject.lease())

        val garbage = LicenseLedger.fromJson(JSONObject().put("lease", "x").put("events", 3), project, publicKey)
        assertNull(garbage.lease())
        assertTrue(garbage.events().isEmpty())
    }

    @Test
    fun ledgers_arePerProject() {
        val a = ledgerWith(lease("LA", 2))
        val b = LicenseLedger("p-2", publicKey)
        assertFalse(b.adopt(lease("LA", 2), null, install, rc))
        assertNull(b.lease())
        assertNotNull(a.lease())

        a.recordReserved("T1", "one_stop", rc, null, at, "e1")
        assertEquals(1, a.freePermits())
        assertEquals(0, b.freePermits())
        assertFalse(b.isHeld("T1"))
        assertEquals(denied(DenyReason.NO_LEASE), b.canStart("T1", "one_stop", rc))
    }
}
