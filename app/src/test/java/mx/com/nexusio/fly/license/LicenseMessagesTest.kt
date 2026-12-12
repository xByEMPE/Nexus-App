package mx.com.nexusio.fly.license

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseMessagesTest {

    private fun view(pkg: String = "b_integral", confirmed: Int = 3, total: Int = 10, free: Int = 4, refusal: String? = null) =
        LicenseView(pkg, confirmed, total, free, refusal)

    // --- deny ---

    @Test
    fun denyTextsForEveryReason() {
        assertEquals(
            "Sin licencia activa en este control. Conéctate a internet con el control encendido.",
            LicenseMessages.deny(DenyReason.NO_LEASE)
        )
        assertEquals("Tu paquete no incluye este método de inspección.", LicenseMessages.deny(DenyReason.METHOD_NOT_IN_PACKAGE))
        assertEquals("Conecta el control remoto para continuar.", LicenseMessages.deny(DenyReason.RC_NOT_CONNECTED))
        assertEquals("Este control no es el registrado en la licencia.", LicenseMessages.deny(DenyReason.WRONG_RC))
        assertEquals("Conéctate a internet para empezar una turbina nueva.", LicenseMessages.deny(DenyReason.NEEDS_SYNC))
        assertEquals(
            "Sin turbinas disponibles en este control. Conéctate a internet para recargar.",
            LicenseMessages.deny(DenyReason.NO_PERMITS)
        )
        assertEquals("No se pudo registrar la turbina. Intenta de nuevo.", LicenseMessages.deny(DenyReason.INVALID_EVENT))
    }

    @Test
    fun everyDenyReasonHasANonEmptyText() {
        DenyReason.values().forEach { assertTrue("sin texto: $it", LicenseMessages.deny(it).isNotBlank()) }
    }

    // --- refusal ---

    @Test
    fun refusalTextsForKnownCodes() {
        assertEquals("La licencia del proyecto está suspendida o terminada.", LicenseMessages.refusal("license_inactive"))
        assertEquals("Este control fue dado de baja de la licencia.", LicenseMessages.refusal("controller_revoked"))
        assertEquals("Se alcanzó el número de controles de la licencia.", LicenseMessages.refusal("controller_limit"))
        assertEquals("El proyecto no tiene licencia.", LicenseMessages.refusal("license_missing"))
    }

    @Test
    fun refusalUnknownCodeGetsGenericTextWithoutTheRawCode() {
        assertEquals("No se pudo validar la licencia.", LicenseMessages.refusal("lease_not_found"))
        assertEquals("No se pudo validar la licencia.", LicenseMessages.refusal("algo_raro"))
        assertEquals("No se pudo validar la licencia.", LicenseMessages.refusal(""))
    }

    // --- status ---

    @Test
    fun statusOnline() {
        assertEquals(
            "Licencia: 3/10 máquinas · 4 turbinas disponibles en este control",
            LicenseMessages.status(view(), offline = false)
        )
    }

    @Test
    fun statusOffline() {
        assertEquals(
            "Licencia: 3/10 máquinas · 4 turbinas disponibles en este control · sin conexión",
            LicenseMessages.status(view(), offline = true)
        )
    }

    // --- statusLine: lo que muestra la pantalla según status() ---

    @Test
    fun statusLineWithLeaseShowsCounts() {
        assertEquals(
            "Licencia: 3/10 máquinas · 4 turbinas disponibles en este control · sin conexión",
            LicenseMessages.statusLine(view(refusal = null), offline = true)
        )
    }

    @Test
    fun statusLineWithLeaseIgnoresOldRefusal() {
        assertEquals(
            "Licencia: 3/10 máquinas · 4 turbinas disponibles en este control",
            LicenseMessages.statusLine(view(refusal = "controller_limit"), offline = false)
        )
    }

    @Test
    fun statusLineRefusalWithoutLeaseShowsRefusal() {
        assertEquals(
            "La licencia del proyecto está suspendida o terminada.",
            LicenseMessages.statusLine(LicenseView("", 0, 0, 0, "license_inactive"), offline = false)
        )
        assertEquals(
            "No se pudo validar la licencia.",
            LicenseMessages.statusLine(LicenseView("", 0, 0, 0, "lease_not_found"), offline = true)
        )
    }

    @Test
    fun statusLineWithoutLeaseOrRefusalShowsNoLease() {
        val noLease = "Sin licencia activa en este control. Conéctate a internet con el control encendido."
        assertEquals(noLease, LicenseMessages.statusLine(null, offline = false))
        assertEquals(noLease, LicenseMessages.statusLine(LicenseView("", 0, 0, 0, null), offline = true))
    }

    // --- allowedMethods ---

    @Test
    fun allowedMethodsPerPackage() {
        assertEquals(setOf("three_stop"), LicenseMessages.allowedMethods("a_three_stop"))
        assertEquals(setOf("one_stop"), LicenseMessages.allowedMethods("a_one_stop"))
        assertEquals(setOf("three_stop", "one_stop"), LicenseMessages.allowedMethods("b_integral"))
    }

    @Test
    fun allowedMethodsWithoutLeaseLeavesBothOpen() {
        // Sin lote no se restringe el selector: la revisión al despegar es la que niega.
        assertEquals(setOf("three_stop", "one_stop"), LicenseMessages.allowedMethods(""))
        assertEquals(setOf("three_stop", "one_stop"), LicenseMessages.allowedMethods(null))
    }

    @Test
    fun allowedMethodsUnknownPackageAllowsNothing() {
        assertEquals(emptySet<String>(), LicenseMessages.allowedMethods("c_futuro"))
    }

    // --- assetIdFor ---

    @Test
    fun assetIdForFindsTurbineByName() {
        val cache = """[{"id":"a-1","name":"WTG-01"},{"id":"a-2","name":"WTG-02"}]"""
        assertEquals("a-2", LicenseMessages.assetIdFor(cache, "WTG-02"))
    }

    @Test
    fun assetIdForMissingTurbineOrBadCacheIsNull() {
        assertNull(LicenseMessages.assetIdFor("""[{"id":"a-1","name":"WTG-01"}]""", "WTG-09"))
        assertNull(LicenseMessages.assetIdFor("""[{"name":"WTG-01"}]""", "WTG-01"))
        assertNull(LicenseMessages.assetIdFor("""[{"id":"","name":"WTG-01"}]""", "WTG-01"))
        assertNull(LicenseMessages.assetIdFor("[]", "WTG-01"))
        assertNull(LicenseMessages.assetIdFor("no es json", "WTG-01"))
        assertNull(LicenseMessages.assetIdFor(null, "WTG-01"))
    }

    @Test
    fun turbineNotFoundText() {
        assertEquals("No se encontró la turbina en el proyecto.", LicenseMessages.TURBINE_NOT_FOUND)
    }
}
