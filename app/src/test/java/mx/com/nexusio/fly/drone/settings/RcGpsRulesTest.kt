package mx.com.nexusio.fly.drone.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RcGpsRulesTest {
    @Test fun rcGps_unsupportedCodes_hideOption() {
        assertTrue(RcGpsRules.isUnsupportedError("UNSUPPORTED"))
        assertTrue(RcGpsRules.isUnsupportedError("REQUEST_HANDLER_NOT_FOUND"))
        assertTrue(RcGpsRules.isUnsupportedError("feature_not_supported"))
    }

    @Test fun rcGps_transientCodes_keepOption() {
        assertFalse(RcGpsRules.isUnsupportedError("TIMEOUT"))
        assertFalse(RcGpsRules.isUnsupportedError("DISCONNECTED"))
        assertFalse(RcGpsRules.isUnsupportedError(null))
    }

    @Test fun rcGps_validPosition_hasFix() = assertTrue(RcGpsRules.hasFix(true, 19.4, -99.1))
    @Test fun rcGps_invalidFlag_noFix() = assertFalse(RcGpsRules.hasFix(false, 19.4, -99.1))
    @Test fun rcGps_zeroZero_noFix() = assertFalse(RcGpsRules.hasFix(true, 0.0, 0.0))
    @Test fun rcGps_missingCoordinates_noFix() = assertFalse(RcGpsRules.hasFix(null, null, -99.1))
}
