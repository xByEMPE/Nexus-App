package mx.com.nexusio.fly.license

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LeaseVerifierTest {

    private val vector = JSONObject(
        javaClass.getResource("/license/test-vector.json")!!.readText(Charsets.UTF_8)
    )
    private val publicKey = vector.getString("public_key")
    private val lease = SignedLease.fromJson(vector.getJSONObject("lease"))!!

    /** Cambia el carácter en [i] por otro también válido en base64url. */
    private fun flip(s: String, i: Int): String {
        val c = if (s[i] == 'A') 'B' else 'A'
        return s.substring(0, i) + c + s.substring(i + 1)
    }

    @Test
    fun vector_verifies() {
        val p = LeaseVerifier.verify(lease, publicKey)
        assertNotNull(p)
        p!!
        assertEquals("a_one_stop", p.packageCode)
        assertEquals("00000000-0000-4000-8000-000000000001", p.leaseId)
        assertEquals("00000000-0000-4000-8000-000000000002", p.licenseId)
        assertEquals("00000000-0000-4000-8000-000000000003", p.projectId)
        assertEquals("RC-Ñandú-01", p.rcSerial)
        assertEquals("00000000-0000-4000-8000-000000000004", p.installId)
        assertEquals(5, p.permits)
        assertEquals(20, p.machinesTotal)
        assertEquals(3, p.machinesHeld)
        assertEquals(1, p.machinesConfirmed)
        assertEquals(12, p.available)
        assertEquals(
            mapOf(
                "00000000-0000-4000-8000-000000000005" to "reserved",
                "00000000-0000-4000-8000-000000000006" to "completed",
                "00000000-0000-4000-8000-000000000007" to "confirmed",
            ),
            p.held
        )
        assertEquals("2026-12-12T12:00:00+00:00", p.issuedAt)
    }

    @Test
    fun tamperedPayload_isNull() {
        assertNull(LeaseVerifier.verify(lease.copy(payload = flip(lease.payload, 40)), publicKey))
    }

    @Test
    fun tamperedSig_isNull() {
        assertNull(LeaseVerifier.verify(lease.copy(sig = flip(lease.sig, 10)), publicKey))
    }

    @Test
    fun nonCanonicalTrailingBits_areRejected() {
        // 64 bytes en 86 caracteres: los 4 bits bajos del último carácter deben ser 0.
        val last = lease.sig.last()
        val alt = if (last == 'g') 'h' else 'g'
        assertNull(LeaseVerifier.verify(lease.copy(sig = lease.sig.dropLast(1) + alt), publicKey))
    }

    @Test
    fun shortKey_isNull() {
        val raw = java.util.Base64.getUrlDecoder().decode(publicKey)
        val key31 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw.copyOf(31))
        assertNull(LeaseVerifier.verify(lease, key31))
        assertNull(LeaseVerifier.verify(lease, publicKey.dropLast(2)))
    }

    @Test
    fun nonBase64Sig_isNullWithoutThrowing() {
        assertNull(LeaseVerifier.verify(lease.copy(sig = "no es base64!!"), publicKey))
        assertNull(LeaseVerifier.verify(lease.copy(sig = lease.sig.replace(lease.sig[5], '+')), publicKey))
        assertNull(LeaseVerifier.verify(lease.copy(sig = lease.sig + "="), publicKey))
        assertNull(LeaseVerifier.verify(lease.copy(sig = lease.sig + "A"), publicKey))
        assertNull(LeaseVerifier.verify(lease.copy(sig = ""), publicKey))
        assertNull(LeaseVerifier.verify(lease.copy(payload = "%%%"), publicKey))
    }

    @Test
    fun emptyKey_isNull() {
        assertNull(LeaseVerifier.verify(lease, ""))
        assertNull(LeaseVerifier.verify(lease, "   "))
    }

    @Test
    fun signedLease_jsonRoundTrip() {
        assertEquals(lease, SignedLease.fromJson(lease.toJson()))
        assertNull(SignedLease.fromJson(JSONObject().put("kid", "k").put("payload", "x")))
        assertNull(SignedLease.fromJson(JSONObject().put("kid", "k").put("payload", 1).put("sig", "s")))
    }

    @Test
    fun payloadParse_rejectsMissingOrWrongTypes() {
        val good = vector.getJSONObject("payload")
        assertNotNull(LeasePayload.parse(good.toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).apply { remove("permits") }.toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).put("permits", "5").toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).put("permits", 5.5).toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).put("lease_id", 7).toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).put("held", "x").toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).apply { remove("issued_at") }.toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).put("permits", -1).toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).put("issued_at", "ayer").toString()))
        assertNull(LeasePayload.parse(JSONObject(good.toString()).put("issued_at", "2026-12-12T12:00:00").toString()))
        assertNull(LeasePayload.parse("no json"))
        assertNull(LeasePayload.parse("[]"))
    }

    @Test
    fun allows_followsPackageTable() {
        val base = LeasePayload.parse(vector.getJSONObject("payload").toString())!!
        assertEquals(true, base.copy(packageCode = "a_one_stop").allows("one_stop"))
        assertEquals(false, base.copy(packageCode = "a_one_stop").allows("three_stop"))
        assertEquals(true, base.copy(packageCode = "a_three_stop").allows("three_stop"))
        assertEquals(false, base.copy(packageCode = "a_three_stop").allows("one_stop"))
        assertEquals(true, base.copy(packageCode = "b_integral").allows("one_stop"))
        assertEquals(true, base.copy(packageCode = "b_integral").allows("three_stop"))
        assertEquals(false, base.copy(packageCode = "b_integral").allows("other"))
        assertEquals(false, base.copy(packageCode = "z_unknown").allows("one_stop"))
    }

    @Test
    fun isoTime_parsesServerAndAppFormats() {
        assertEquals(0L, IsoTime.parseMicros("1970-01-01T00:00:00Z"))
        assertEquals(0L, IsoTime.parseMicros("1970-01-01T00:00:00+00:00"))
        assertEquals(0L, IsoTime.parseMicros("1969-12-31T18:00:00-06:00"))
        assertEquals(123_456L, IsoTime.parseMicros("1970-01-01T00:00:00.123456+00:00"))
        assertEquals(500_000L, IsoTime.parseMicros("1970-01-01T00:00:00.5Z"))
        assertEquals(1_000_000L, IsoTime.parseMicros("1970-01-01 00:00:01+0000"))
        assertEquals(-3_600_000_000L, IsoTime.parseMicros("1970-01-01T00:00:00+01"))
        // 2026-12-12T12:00:00Z = 1_796_990_400 s (comprobado con java.time en la JVM de pruebas)
        val expected = java.time.Instant.parse("2026-12-12T12:00:00Z").epochSecond * 1_000_000L
        assertEquals(expected, IsoTime.parseMicros("2026-12-12T12:00:00+00:00"))
        assertEquals(expected, IsoTime.parseMicros("2026-12-12T06:00:00-06:00"))
        assertEquals(
            java.time.Instant.parse("2024-02-29T23:59:59Z").epochSecond * 1_000_000L,
            IsoTime.parseMicros("2024-02-29T23:59:59Z")
        )
    }

    @Test
    fun isoTime_rejectsInvalid() {
        listOf(
            "", "ayer", "2026-12-12", "2026-12-12T12:00:00", "2026-12-12T12:00Z", "2026-02-29T00:00:00Z",
            "2026-13-01T00:00:00Z", "2026-12-32T00:00:00Z", "2026-12-12T24:00:00Z", "2026-12-12T12:60:00Z",
            "2026-12-12T12:00:60Z", "2026-12-12T12:00:00+19:00", "2026-12-12T12:00:00+05:60",
            "2026-12-12T12:00:00.Z", "2026-12-12T12:00:00.1234567890Z", " 2026-12-12T12:00:00Z",
            "2026-12-12T12:00:00Z ", "٢٠٢٦-12-12T12:00:00Z",
        ).forEach { assertNull(it, IsoTime.parseMicros(it)) }
    }
}
