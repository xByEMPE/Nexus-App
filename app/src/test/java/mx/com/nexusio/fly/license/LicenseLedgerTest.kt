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

    /** Ids de turbina y de evento con forma de UUID, como los exige license_sync. */
    private fun t(n: Int) = "00000000-0000-4000-8000-%012d".format(n)
    private fun e(n: Int) = "10000000-0000-4000-8000-%012d".format(n)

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
        issuedAt: String = at,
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
            .put("issued_at", issuedAt)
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
        assertEquals(denied(DenyReason.NO_LEASE), ledger.canStart(t(1), "one_stop", rc))
        assertEquals(denied(DenyReason.NO_LEASE), ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1)))
        assertTrue(ledger.events().isEmpty())
    }

    @Test
    fun methodOutsidePackage_denied() {
        val ledger = ledgerWith(lease("L1", 2, pkg = "a_three_stop"))
        assertEquals(denied(DenyReason.METHOD_NOT_IN_PACKAGE), ledger.canStart(t(1), "one_stop", rc))
        assertEquals(StartDecision.Allowed, ledger.canStart(t(1), "three_stop", rc))
    }

    @Test
    fun wrongOrMissingRc_denied() {
        val ledger = ledgerWith(lease("L1", 2))
        assertEquals(denied(DenyReason.RC_NOT_CONNECTED), ledger.canStart(t(1), "one_stop", null))
        assertEquals(denied(DenyReason.WRONG_RC), ledger.canStart(t(1), "one_stop", "RC-2"))
        assertEquals(denied(DenyReason.WRONG_RC), ledger.recordReserved(t(1), "one_stop", "RC-2", null, at, e(1)))
        assertTrue(ledger.events().isEmpty())
        assertEquals(2, ledger.freePermits())
    }

    @Test
    fun newTurbine_consumesPermit() {
        val ledger = ledgerWith(lease("L1", 2))
        assertEquals(StartDecision.Allowed, ledger.recordReserved(t(1), "one_stop", rc, "AC-1", at, e(1)))
        assertEquals(1, ledger.freePermits())
        assertEquals(
            listOf(LedgerEvent(e(1), "L1", t(1), "reserved", "one_stop", at, "AC-1")),
            ledger.events()
        )
        assertTrue(ledger.isHeld(t(1)))

        assertEquals(StartDecision.Allowed, ledger.recordReserved(t(1), "one_stop", rc, "AC-1", at, e(101)))
        assertEquals(1, ledger.freePermits())
        assertEquals(1, ledger.events().size)
    }

    @Test
    fun heldTurbine_alwaysAllowed() {
        val ledger = ledgerWith(lease("L1", 0, held = mapOf(t(9) to "reserved")))
        assertTrue(ledger.isHeld(t(9)))
        assertEquals(StartDecision.Allowed, ledger.canStart(t(9), "one_stop", rc))
        assertEquals(StartDecision.Allowed, ledger.recordReserved(t(9), "one_stop", rc, null, at, e(1)))
        assertTrue(ledger.events().isEmpty())
        assertEquals(0, ledger.freePermits())
        assertEquals(denied(DenyReason.NO_PERMITS), ledger.canStart(t(1), "one_stop", rc))
    }

    @Test
    fun noPermits_denied() {
        val ledger = ledgerWith(lease("L1", 1))
        assertEquals(StartDecision.Allowed, ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1)))
        assertEquals(0, ledger.freePermits())
        assertEquals(denied(DenyReason.NO_PERMITS), ledger.canStart(t(2), "one_stop", rc))
        assertEquals(denied(DenyReason.NO_PERMITS), ledger.recordReserved(t(2), "one_stop", rc, null, at, e(2)))
        assertEquals(1, ledger.events().size)
    }

    @Test
    fun ledger_reportedLeaseBlocksNewTurbines() {
        val ledger = ledgerWith(lease("L1", 5))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        assertFalse(ledger.isReported())
        val report = ledger.buildReport()
        assertEquals("L1", report!!.leaseId)
        assertTrue(ledger.isReported())
        assertEquals(denied(DenyReason.NEEDS_SYNC), ledger.canStart(t(2), "one_stop", rc))
        assertEquals(denied(DenyReason.NEEDS_SYNC), ledger.recordReserved(t(2), "one_stop", rc, null, at, e(2)))
        assertEquals(StartDecision.Allowed, ledger.canStart(t(1), "one_stop", rc))
        // Sin respuesta, el siguiente reporte vuelve a mandar lo mismo (no se pierde nada)
        assertEquals(report, ledger.buildReport())
    }

    @Test
    fun restoreReported_undoesMarkOfAReportThatNeverLeft() {
        val ledger = ledgerWith(lease("L1", 5))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        val before = ledger.reportedMark()
        assertNull(before)
        ledger.buildReport()
        assertTrue(ledger.isReported())

        ledger.restoreReported(before)
        assertFalse(ledger.isReported())
        assertEquals(1, ledger.events().size)
        assertEquals(StartDecision.Allowed, ledger.canStart(t(2), "one_stop", rc))
        // Persistido sin la marca.
        assertFalse(LicenseLedger.fromJson(ledger.toJson(), project, publicKey).isReported())
    }

    @Test
    fun restoreReported_keepsAnEarlierMark() {
        val ledger = ledgerWith(lease("L1", 5))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        ledger.buildReport()
        val before = ledger.reportedMark()
        assertEquals("L1", before)
        ledger.buildReport()

        ledger.restoreReported(before)
        assertTrue(ledger.isReported())
    }

    @Test
    fun adopt_acksSentEventsOnly() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        val sent = ledger.buildReport()!!
        assertEquals(listOf(e(1)), sent.events.map { it.clientEventId })
        assertTrue(ledger.recordCompleted(t(1), "one_stop", null, at, e(2)))

        assertTrue(ledger.adopt(lease("L2", 2, held = mapOf(t(1) to "reserved")), sent, install, rc))
        assertEquals("L2", ledger.lease()!!.leaseId)
        assertFalse(ledger.isReported())
        assertEquals(listOf(e(2)), ledger.events().map { it.clientEventId })
        assertEquals("L1", ledger.events().single().leaseId)
        // La reserva local ya enviada se suelta: la cubre `held` y no gasta del lote nuevo
        assertTrue(ledger.isHeld(t(1)))
        assertEquals(2, ledger.freePermits())
        assertEquals(StartDecision.Allowed, ledger.canStart(t(2), "one_stop", rc))

        val next = ledger.buildReport()!!
        assertEquals("L1", next.leaseId)
        assertEquals(listOf(e(2)), next.events.map { it.clientEventId })
        // Era el lote viejo: el vigente no queda reportado
        assertFalse(ledger.isReported())
    }

    @Test
    fun adopt_keepsUnsentReservations() {
        // Un evento de un lote viejo se reporta primero; el servidor devuelve el mismo lote abierto.
        val ledger = ledgerWith(lease("L1", 3))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        val sent1 = ledger.buildReport()!!
        ledger.recordCompleted(t(1), "one_stop", null, at, e(2))
        assertTrue(ledger.adopt(lease("L2", 3, held = mapOf(t(1) to "reserved")), sent1, install, rc))
        ledger.recordReserved(t(2), "one_stop", rc, null, at, e(3))
        assertEquals(2, ledger.freePermits())

        val older = ledger.buildReport()!!
        assertEquals(Report("L1", listOf(ledger.events()[0])), older)
        assertTrue(ledger.adopt(lease("L2", 3, held = mapOf(t(1) to "confirmed")), older, install, rc))
        assertEquals(listOf(e(3)), ledger.events().map { it.clientEventId })
        assertTrue(ledger.isHeld(t(2)))
        assertEquals(2, ledger.freePermits())

        val current = ledger.buildReport()!!
        assertEquals("L2", current.leaseId)
        assertEquals(listOf(e(3)), current.events.map { it.clientEventId })
        assertTrue(ledger.isReported())
    }

    @Test
    fun adopt_rejectsForeignLease() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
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
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        val sent = ledger.buildReport()
        ledger.acknowledgeRefused(sent)
        assertTrue(ledger.events().isEmpty())
        assertNull(ledger.lease())
        assertFalse(ledger.isHeld(t(1)))
        assertNull(ledger.buildReport())
        assertEquals(denied(DenyReason.NO_LEASE), ledger.canStart(t(1), "one_stop", rc))
    }

    @Test
    fun refused_keepsEventsNotSent() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        val sent = ledger.buildReport()
        ledger.recordCompleted(t(1), "one_stop", null, at, e(2))
        ledger.acknowledgeRefused(sent)
        assertNull(ledger.lease())
        assertEquals(Report("L1", ledger.events()), ledger.buildReport())
        assertEquals(listOf(e(2)), ledger.events().map { it.clientEventId })
    }

    @Test
    fun clearLease_keepsJournal() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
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
        val ledger = ledgerWith(lease("L1", 3, held = mapOf(t(8) to "completed", t(9) to "confirmed", t(7) to "reserved")))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        assertTrue(ledger.recordCompleted(t(1), "one_stop", "AC-1", at, e(2)))
        assertFalse(ledger.recordCompleted(t(1), "one_stop", "AC-1", at, e(3)))
        assertFalse(ledger.recordCompleted(t(8), "one_stop", null, at, e(4)))
        assertFalse(ledger.recordCompleted(t(9), "one_stop", null, at, e(5)))
        assertTrue(ledger.recordCompleted(t(7), "one_stop", null, at, e(6)))
        assertEquals(listOf(e(1), e(2), e(6)), ledger.events().map { it.clientEventId })
        assertEquals(LedgerEvent(e(2), "L1", t(1), "completed", "one_stop", at, "AC-1"), ledger.events()[1])
        // Sin lote no hay con qué reportarlo
        ledger.clearLease()
        assertFalse(ledger.recordCompleted(t(2), "one_stop", null, at, e(7)))
    }

    @Test
    fun freePermits_neverNegative() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        ledger.recordReserved(t(2), "one_stop", rc, null, at, e(2))
        // El mismo lote vuelve con menos permisos (sin reporte): las reservas siguen pendientes
        assertTrue(ledger.adopt(lease("L1", 1), null, install, rc))
        assertEquals(0, ledger.freePermits())
        assertEquals(denied(DenyReason.NO_PERMITS), ledger.canStart(t(3), "one_stop", rc))
    }

    @Test
    fun report_jsonMatchesEdgeFunctionContract() {
        val r = Report(
            "L1",
            listOf(
                LedgerEvent(e(1), "L1", t(1), "reserved", "one_stop", at, "AC-1"),
                LedgerEvent(e(2), "L1", t(1), "completed", "three_stop", at, null),
            )
        )
        val o = r.toJson()
        assertEquals(setOf("lease_id", "events"), o.keySet())
        assertEquals("L1", o.getString("lease_id"))
        val evs = o.getJSONArray("events")
        assertEquals(2, evs.length())
        val e1 = evs.getJSONObject(0)
        assertEquals(setOf("client_event_id", "asset_id", "type", "method", "at", "aircraft_serial"), e1.keySet())
        assertEquals(e(1), e1.getString("client_event_id"))
        assertEquals(t(1), e1.getString("asset_id"))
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
        repeat(501) { ledger.recordReserved(t(it), "one_stop", rc, null, at, e(it)) }
        val r = ledger.buildReport()!!
        assertEquals(500, r.events.size)
        assertEquals(e(0), r.events.first().clientEventId)
    }

    @Test
    fun ledger_roundTripsJson() {
        val ledger = ledgerWith(lease("L1", 3, held = mapOf(t(9) to "completed")))
        ledger.recordReserved(t(1), "one_stop", rc, "AC-1", at, e(1))
        ledger.recordCompleted(t(1), "one_stop", null, at, e(2))
        ledger.buildReport()

        val copy = LicenseLedger.fromJson(ledger.toJson(), project, publicKey)
        assertEquals(ledger.lease(), copy.lease())
        assertEquals(ledger.events(), copy.events())
        assertTrue(copy.isReported())
        assertTrue(copy.isHeld(t(1)))
        assertTrue(copy.isHeld(t(9)))
        assertEquals(2, copy.freePermits())
        assertEquals(denied(DenyReason.NEEDS_SYNC), copy.canStart(t(2), "one_stop", rc))
        assertEquals(ledger.toJson().toString(), copy.toJson().toString())
        // Y sobrevive a texto (como lo guarda LicenseStore)
        val again = LicenseLedger.fromJson(JSONObject(ledger.toJson().toString()), project, publicKey)
        assertEquals(ledger.events(), again.events())
        assertEquals(ledger.lease(), again.lease())
    }

    @Test
    fun fromJson_dropsLeaseThatDoesNotVerify() {
        val ledger = ledgerWith(lease("L1", 3))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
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

        a.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        assertEquals(1, a.freePermits())
        assertEquals(0, b.freePermits())
        assertFalse(b.isHeld(t(1)))
        assertEquals(denied(DenyReason.NO_LEASE), b.canStart(t(1), "one_stop", rc))
    }

    // --- Fix round 1: eventos que el servidor rechazaría y lotes repetidos ---

    @Test
    fun recordReserved_rejectsUnreportableEvents() {
        val ledger = ledgerWith(lease("L1", 2))
        val invalid = denied(DenyReason.INVALID_EVENT)
        assertEquals(invalid, ledger.recordReserved(t(1), "one_stop", rc, null, at, "e1"))
        assertEquals(invalid, ledger.recordReserved("T1", "one_stop", rc, null, at, e(1)))
        assertEquals(invalid, ledger.recordReserved(t(1), "one_stop", rc, null, "", e(1)))
        assertEquals(invalid, ledger.recordReserved(t(1), "one_stop", rc, null, "ayer", e(1)))
        assertEquals(invalid, ledger.recordReserved(t(1), "one_stop", rc, null, "2026-13-01T00:00:00Z", e(1)))
        assertEquals(invalid, ledger.recordReserved(t(1), "one_stop", rc, null, "2026-12-12T12:00:00", e(1)))
        assertEquals(denied(DenyReason.METHOD_NOT_IN_PACKAGE), ledger.recordReserved(t(1), "ONE_STOP", rc, null, at, e(1)))
        assertTrue(ledger.events().isEmpty())
        assertFalse(ledger.isHeld(t(1)))
        assertEquals(2, ledger.freePermits())
        assertEquals(StartDecision.Allowed, ledger.recordReserved(t(1), "one_stop", rc, null, "2026-12-12T06:00:00.123-06:00", e(1)))
        assertEquals(1, ledger.events().size)
    }

    @Test
    fun recordReserved_heldTurbineStaysAllowedEvenWithBadEventId() {
        // No se agrega evento, así que un id malo no debe dejar en tierra al piloto
        val ledger = ledgerWith(lease("L1", 0, held = mapOf(t(9) to "reserved")))
        assertEquals(StartDecision.Allowed, ledger.recordReserved(t(9), "one_stop", rc, null, "x", "x"))
        assertTrue(ledger.events().isEmpty())
    }

    @Test
    fun recordCompleted_rejectsUnreportableEvents() {
        val ledger = ledgerWith(lease("L1", 2))
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        assertFalse(ledger.recordCompleted(t(1), "other", null, at, e(2)))
        assertFalse(ledger.recordCompleted(t(1), "", null, at, e(2)))
        assertFalse(ledger.recordCompleted(t(1), "one_stop", null, at, "e2"))
        assertFalse(ledger.recordCompleted("T1", "one_stop", null, at, e(2)))
        assertFalse(ledger.recordCompleted(t(1), "one_stop", null, "", e(2)))
        assertFalse(ledger.recordCompleted(t(1), "one_stop", null, "2026-02-29T00:00:00Z", e(2)))
        assertEquals(listOf(e(1)), ledger.events().map { it.clientEventId })
        assertTrue(ledger.recordCompleted(t(1), "one_stop", null, at, e(2)))
    }

    @Test
    fun longAircraftSerial_isTruncatedAndBlankIsNull() {
        val ledger = ledgerWith(lease("L1", 3))
        ledger.recordReserved(t(1), "one_stop", rc, "S".repeat(200), at, e(1))
        assertEquals("S".repeat(128), ledger.events()[0].aircraftSerial)
        ledger.recordReserved(t(2), "one_stop", rc, "   ", at, e(2))
        assertNull(ledger.events()[1].aircraftSerial)
        // Sin partir un emoji (par sustituto) en el corte
        ledger.recordCompleted(t(1), "one_stop", "S".repeat(127) + "\uD83D\uDE81" + "X", at, e(3))
        assertEquals("S".repeat(127), ledger.events()[2].aircraftSerial)
    }

    @Test
    fun fromJson_dropsUnreportableStoredEvents() {
        val ledger = ledgerWith(lease("L1", 3))
        ledger.recordReserved(t(1), "one_stop", rc, "S".repeat(10), at, e(1))
        val state = ledger.toJson()
        val evs = state.getJSONArray("events")
        evs.put(JSONObject(evs.getJSONObject(0).toString()).put("client_event_id", "x"))
        evs.put(JSONObject(evs.getJSONObject(0).toString()).put("client_event_id", e(2)).put("method", "warp"))
        evs.put(JSONObject(evs.getJSONObject(0).toString()).put("client_event_id", e(3)).put("at", "mañana"))
        evs.put(JSONObject(evs.getJSONObject(0).toString()).put("client_event_id", e(4)).put("aircraft_serial", "S".repeat(300)))
        val copy = LicenseLedger.fromJson(state, project, publicKey)
        assertEquals(listOf(e(1), e(4)), copy.events().map { it.clientEventId })
        assertEquals("S".repeat(128), copy.events()[1].aircraftSerial)
        assertEquals(2, copy.buildReport()!!.events.size)
    }

    @Test
    fun adopt_rejectsReplayOfReportedLease() {
        val l1 = lease("L1", 5)
        val ledger = ledgerWith(l1)
        ledger.recordReserved(t(1), "one_stop", rc, null, at, e(1))
        val sent = ledger.buildReport()
        assertTrue(ledger.isReported())
        val before = ledger.toJson().toString()

        assertFalse(ledger.adopt(l1, sent, install, rc))
        assertFalse(ledger.adopt(l1, null, install, rc))
        assertEquals(before, ledger.toJson().toString())
        assertTrue(ledger.isReported())
        assertEquals(denied(DenyReason.NEEDS_SYNC), ledger.canStart(t(2), "one_stop", rc))
        assertEquals(1, ledger.events().size)

        // La respuesta auténtica trae otro lote y sí se adopta
        assertTrue(ledger.adopt(lease("L2", 5, held = mapOf(t(1) to "reserved"), issuedAt = "2026-12-12T13:00:00Z"), sent, install, rc))
        assertEquals(StartDecision.Allowed, ledger.canStart(t(2), "one_stop", rc))
    }

    @Test
    fun adopt_rejectsOlderLeaseOfSameRc() {
        val ledger = ledgerWith(lease("L2", 2, issuedAt = "2026-12-12T13:00:00.000001+00:00"))
        val before = ledger.toJson().toString()
        assertFalse(ledger.adopt(lease("L1", 9, issuedAt = "2026-12-12T13:00:00+00:00"), null, install, rc))
        assertFalse(ledger.adopt(lease("L1", 9, issuedAt = "2026-12-12T08:00:00-04:00"), null, install, rc))
        assertEquals(before, ledger.toJson().toString())
        assertEquals("L2", ledger.lease()!!.leaseId)

        // El mismo lote (igual issued_at, aunque escrito en otra zona) sí: el servidor devuelve el lote abierto
        assertTrue(ledger.adopt(lease("L2", 2, issuedAt = "2026-12-12T07:00:00.000001-06:00"), null, install, rc))
        // Y uno más nuevo también
        assertTrue(ledger.adopt(lease("L3", 2, issuedAt = "2026-12-12T13:00:01Z"), null, install, rc))
        assertEquals("L3", ledger.lease()!!.leaseId)
    }

    @Test
    fun adopt_acceptsOlderOpenLeaseOfAnotherRc() {
        // Un lote abierto por control: al volver al RC-1, el servidor devuelve su lote abierto, más viejo que el del RC-2
        val ledger = ledgerWith(lease("LA", 3, issuedAt = "2026-12-12T08:00:00Z"))
        assertTrue(ledger.adopt(lease("LB", 3, rcSerial = "RC-2", issuedAt = "2026-12-12T09:00:00Z"), null, install, "RC-2"))
        assertTrue(ledger.adopt(lease("LA", 3, issuedAt = "2026-12-12T08:00:00Z"), null, install, rc))
        assertEquals("LA", ledger.lease()!!.leaseId)
        assertEquals(StartDecision.Allowed, ledger.canStart(t(1), "one_stop", rc))
    }

    @Test
    fun leaseWithUnparsableIssuedAt_isRejected() {
        val ledger = LicenseLedger(project, publicKey)
        assertFalse(ledger.adopt(lease("L1", 2, issuedAt = "hoy"), null, install, rc))
        assertFalse(ledger.adopt(lease("L1", 2, issuedAt = "2026-12-12"), null, install, rc))
        assertNull(ledger.lease())
    }
}
