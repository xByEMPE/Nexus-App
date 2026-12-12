package mx.com.nexusio.fly.license

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class LicenseClientTest {

    private val leaseJson = JSONObject().put("kid", "v1").put("payload", "cGF5").put("sig", "c2ln")

    @Test
    fun parse200_withLease_isOk() {
        val body = JSONObject().put("report", JSONObject.NULL).put("lease", leaseJson).toString()
        assertEquals(SyncResult.Ok(SignedLease("v1", "cGF5", "c2ln")), LicenseClient.parse(200, body))
    }

    @Test
    fun parse409WithReport() {
        val body = JSONObject()
            .put("error", "license_inactive")
            .put("report", JSONObject().put("applied", 1))
            .toString()
        assertEquals(SyncResult.Refused("license_inactive"), LicenseClient.parse(409, body))
    }

    @Test
    fun parse409WithNullReport_isStillRefused() {
        // La Edge Function manda `report: appliedReport ?? null`: la clave existe aunque el valor sea null.
        val body = """{"error":"controller_limit","report":null}"""
        assertEquals(SyncResult.Refused("controller_limit"), LicenseClient.parse(409, body))
    }

    @Test
    fun parse409WithoutReport_isFailed() {
        assertEquals(
            SyncResult.Failed("controller_limit", 409),
            LicenseClient.parse(409, """{"error":"controller_limit"}""")
        )
    }

    @Test
    fun parse500Html_isInternalError() {
        assertEquals(SyncResult.Failed("internal_error", 500), LicenseClient.parse(500, "<html>"))
    }

    @Test
    fun parse200WithoutLease_isLeaseMissing() {
        assertEquals(SyncResult.Failed("lease_missing", 200), LicenseClient.parse(200, "{}"))
    }

    @Test
    fun parse200WithBrokenLease_isLeaseMissing() {
        val body = JSONObject().put("lease", JSONObject().put("kid", "v1")).toString()
        assertEquals(SyncResult.Failed("lease_missing", 200), LicenseClient.parse(200, body))
    }

    @Test
    fun parseErrors_keepServerCode() {
        assertEquals(SyncResult.Failed("unauthorized", 401), LicenseClient.parse(401, """{"error":"unauthorized"}"""))
        assertEquals(SyncResult.Failed("license_missing", 404), LicenseClient.parse(404, """{"error":"license_missing"}"""))
        assertEquals(
            SyncResult.Failed("signing_unavailable", 503),
            LicenseClient.parse(503, """{"error":"signing_unavailable"}""")
        )
    }

    @Test
    fun parseUnreadableBody_isInternalError() {
        assertEquals(SyncResult.Failed("internal_error", 400), LicenseClient.parse(400, ""))
        assertEquals(SyncResult.Failed("internal_error", 403), LicenseClient.parse(403, "[]"))
        assertEquals(SyncResult.Failed("internal_error", 502), LicenseClient.parse(502, """{"message":"bad gateway"}"""))
    }

    // --- isNotSent: ¿el reporte seguro no salió? ---

    @Test
    fun connectPhaseFailuresBeforeTheBody_areNotSent() {
        assertTrue(LicenseClient.isNotSent(UnknownHostException("x"), bodyStarted = false))
        assertTrue(LicenseClient.isNotSent(ConnectException("x"), bodyStarted = false))
        assertTrue(LicenseClient.isNotSent(NoRouteToHostException("x"), bodyStarted = false))
        assertTrue(LicenseClient.isNotSent(SocketTimeoutException("connect timed out"), bodyStarted = false))
        assertTrue(LicenseClient.isNotSent(SSLHandshakeException("x"), bodyStarted = false))
    }

    @Test
    fun failuresOnceTheBodyStarted_mayHaveBeenApplied() {
        assertFalse(LicenseClient.isNotSent(SocketTimeoutException("read timed out"), bodyStarted = true))
        assertFalse(LicenseClient.isNotSent(SocketException("connection reset"), bodyStarted = true))
        assertFalse(LicenseClient.isNotSent(UnknownHostException("x"), bodyStarted = true))
        assertFalse(LicenseClient.isNotSent(IOException("x"), bodyStarted = true))
    }

    @Test
    fun otherFailuresBeforeTheBody_areNotClassifiedAsNotSent() {
        assertFalse(LicenseClient.isNotSent(SocketException("connection reset"), bodyStarted = false))
        assertFalse(LicenseClient.isNotSent(IOException("x"), bodyStarted = false))
    }
}
