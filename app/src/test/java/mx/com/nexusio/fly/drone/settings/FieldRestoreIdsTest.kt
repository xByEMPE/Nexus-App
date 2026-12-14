package mx.com.nexusio.fly.drone.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldRestoreIdsTest {

    @Test
    fun simpleFields_mapToTheirSettingId() {
        assertEquals(setOf(SettingIds.HEIGHT_LIMIT), FieldRestoreIds.of(Field.HEIGHT_LIMIT, 120))
        assertEquals(setOf(SettingIds.DISTANCE_LIMIT), FieldRestoreIds.of(Field.DISTANCE_LIMIT, 500))
        assertEquals(setOf(SettingIds.DISTANCE_LIMIT_ENABLED), FieldRestoreIds.of(Field.DISTANCE_LIMIT_ENABLED, true))
        assertEquals(setOf(SettingIds.RTH_HEIGHT), FieldRestoreIds.of(Field.RTH_HEIGHT, 60))
        assertEquals(setOf(SettingIds.FAILSAFE), FieldRestoreIds.of(Field.FAILSAFE, "HOVER"))
    }

    @Test
    fun avoidanceDistances_mapByDirection() {
        assertEquals(setOf("avoid.horizontal.braking"), FieldRestoreIds.of(Field.AVOID_H_BRAKE, 3.0))
        assertEquals(setOf("avoid.horizontal.warning"), FieldRestoreIds.of(Field.AVOID_H_WARN, 16.0))
        assertEquals(setOf("avoid.up.braking"), FieldRestoreIds.of(Field.AVOID_UP_BRAKE, 3.0))
        assertEquals(setOf("avoid.up.warning"), FieldRestoreIds.of(Field.AVOID_UP_WARN, 10.0))
        assertEquals(setOf("avoid.down.braking"), FieldRestoreIds.of(Field.AVOID_DOWN_BRAKE, 3.0))
        assertEquals(setOf("avoid.down.warning"), FieldRestoreIds.of(Field.AVOID_DOWN_WARN, 10.0))
    }

    @Test
    fun avoidTypeBrake_alsoClearsTheThreeEnabledIds() {
        assertEquals(
            setOf(SettingIds.AVOID_TYPE, "avoid.up.enabled", "avoid.down.enabled", "avoid.horizontal.enabled"),
            FieldRestoreIds.of(Field.AVOID_TYPE, "BRAKE"),
        )
        assertEquals(setOf(SettingIds.AVOID_TYPE), FieldRestoreIds.of(Field.AVOID_TYPE, "CLOSE"))
        assertEquals(setOf(SettingIds.AVOID_TYPE), FieldRestoreIds.of(Field.AVOID_TYPE, "BYPASS"))
    }

    @Test
    fun battery_isNeverChangedByMissions() {
        assertTrue(FieldRestoreIds.of(Field.BATTERY_LOW, 30).isEmpty())
        assertTrue(FieldRestoreIds.of(Field.BATTERY_SERIOUS, 15).isEmpty())
    }

    @Test
    fun everyIdAMissionRecords_exceptRthPath_isReachableFromAjustes() {
        val dirs = listOf("up", "down", "horizontal")
        val missionIds = setOf(
            SettingIds.FAILSAFE, SettingIds.RTH_HEIGHT, SettingIds.HEIGHT_LIMIT, SettingIds.DISTANCE_LIMIT,
            SettingIds.AVOID_TYPE,
        ) + dirs.flatMap { listOf(SettingIds.avoidEnabled(it), SettingIds.avoidBraking(it), SettingIds.avoidWarning(it)) }
        val reachable = Field.values().flatMap { f ->
            FieldRestoreIds.of(f, if (f == Field.AVOID_TYPE) "BRAKE" else null)
        }.toSet()
        assertEquals(emptySet<String>(), missionIds - reachable)
    }
}
