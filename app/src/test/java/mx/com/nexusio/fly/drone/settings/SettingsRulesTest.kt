package mx.com.nexusio.fly.drone.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRulesTest {
    @Test fun rules_heightWithinRange_ok() = assertEquals(Check.Ok, SettingsRules.heightLimit(100, 20..500, currentRth = 60))
    @Test fun rules_heightAbovePermit_needsConfirm() = assertEquals(Check.NeedsPermitConfirm, SettingsRules.heightLimit(250, 20..500, currentRth = 60))
    @Test fun rules_heightOutOfRange_rejected() = assertTrue(SettingsRules.heightLimit(600, 20..500, 60) is Check.Rejected)
    @Test fun rules_heightBelowRth_rejected() = assertTrue(SettingsRules.heightLimit(50, 20..500, currentRth = 60) is Check.Rejected)
    @Test fun rules_rthAboveHeightLimit_rejected() = assertTrue(SettingsRules.rthHeight(220, 20..500, heightLimit = 200) is Check.Rejected)
    @Test fun rules_rthWithinLimit_ok() = assertEquals(Check.Ok, SettingsRules.rthHeight(150, 20..500, heightLimit = 200))
    @Test fun rules_unknownRange_onlyRelationalChecks() = assertEquals(Check.NeedsPermitConfirm, SettingsRules.heightLimit(300, null, null))
    @Test fun rules_seriousNotBelowLow_rejected() = assertTrue(SettingsRules.batteryThresholds(low = 20, serious = 20) is Check.Rejected)
    @Test fun rules_avoidanceOutOfRange_rejected() = assertTrue(SettingsRules.avoidanceDistance(0.5, 1.0..10.0) is Check.Rejected)
    @Test fun rules_permit_100to150_asks() = assertTrue(SettingsRules.crossesPermitHeight(150, currentLimit = 100))
    @Test fun rules_permit_150to210_doesNotAsk() = assertFalse(SettingsRules.crossesPermitHeight(210, currentLimit = 150))
    @Test fun rules_permit_unknownTo150_asks() = assertTrue(SettingsRules.crossesPermitHeight(150, currentLimit = null))
    @Test fun rules_permit_210to100_doesNotAsk() = assertFalse(SettingsRules.crossesPermitHeight(100, currentLimit = 210))
    @Test fun rules_permit_from120Exactly_asks() = assertTrue(SettingsRules.crossesPermitHeight(121, currentLimit = 120))
    @Test fun rules_heightAlreadyAbovePermit_ok() = assertEquals(Check.Ok, SettingsRules.heightLimit(210, 20..500, currentRth = 60, currentLimit = 150))

    // M4: «Esquivar» solo si el dron ya lo tiene puesto
    @Test fun rules_bypassOfferedOnlyWhenCurrent() {
        assertTrue(SettingsRules.avoidTypeOffered("BYPASS", "BYPASS"))
        assertFalse(SettingsRules.avoidTypeOffered("BYPASS", "BRAKE"))
        assertFalse(SettingsRules.avoidTypeOffered("BYPASS", null))
        assertTrue(SettingsRules.avoidTypeOffered("BRAKE", null))
        assertTrue(SettingsRules.avoidTypeOffered("CLOSE", "BYPASS"))
    }
}
