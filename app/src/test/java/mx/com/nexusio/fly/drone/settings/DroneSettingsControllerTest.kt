package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mx.com.nexusio.fly.drone.onestop.AvoidanceDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DroneSettingsControllerTest {
    private class FakeSettingsPort : DroneSettingsPort {
        val values = HashMap<Field, Any?>()
        val writes = ArrayList<Pair<Field, Any>>()
        val enabledWrites = ArrayList<Pair<AvoidanceDirection, Boolean>>()
        var clampTo: Pair<Field, Any>? = null
        var writeError: Exception? = null
        var readNullAfterWrite = false
        var hang = false
        var hangWrite = false
        var enableError: Exception? = null
        var stepDelayMs = 0L

        override suspend fun read(field: Field): Any? { if (hang) awaitCancellation(); return values[field] }
        override suspend fun write(field: Field, value: Any) {
            if (hang || hangWrite) awaitCancellation()
            if (stepDelayMs > 0) delay(stepDelayMs)
            writeError?.let { throw it }
            writes += field to value
            val c = clampTo
            values[field] = if (c != null && c.first == field) c.second else value
            if (readNullAfterWrite) values[field] = null
        }
        override suspend fun intRange(field: Field): IntRange? = null
        override suspend fun doubleRange(field: Field): ClosedFloatingPointRange<Double>? = null
        override suspend fun setAvoidanceEnabled(direction: AvoidanceDirection, enabled: Boolean) {
            if (stepDelayMs > 0) delay(stepDelayMs)
            enableError?.let { throw it }
            enabledWrites += direction to enabled
        }
        override suspend fun setHomeToAircraft() {}
        override suspend fun setHomeToController() {}
    }

    @Test fun controller_loadAll_unavailableWhenNull() = runBlocking {
        val p = FakeSettingsPort().apply { values[Field.HEIGHT_LIMIT] = 120 }
        val s = DroneSettingsController(p).loadAll()
        assertEquals(FieldState.Value(120), s[Field.HEIGHT_LIMIT])
        assertEquals(FieldState.Unavailable, s[Field.RTH_HEIGHT])
    }

    @Test fun controller_apply_writesThenReadsBack_saved() = runBlocking {
        val p = FakeSettingsPort()
        assertEquals(FieldState.Saved(250), DroneSettingsController(p).apply(Field.HEIGHT_LIMIT, 250))
        assertEquals(listOf(Field.HEIGHT_LIMIT to (250 as Any)), p.writes)
    }

    @Test fun controller_readBackDiffers_showsDroneValue() = runBlocking {
        val p = FakeSettingsPort().apply { clampTo = Field.HEIGHT_LIMIT to 200 }
        assertEquals(FieldState.Adjusted(250, 200), DroneSettingsController(p).apply(Field.HEIGHT_LIMIT, 250))
    }

    @Test fun controller_writeFailsWhenPortThrows() = runBlocking {
        val p = FakeSettingsPort().apply { writeError = Exception("Aircraft disconnected") }
        assertEquals(FieldState.Error("Aircraft disconnected", null), DroneSettingsController(p).apply(Field.HEIGHT_LIMIT, 250))
    }

    @Test fun controller_rereadNull_isError() = runBlocking {
        val p = FakeSettingsPort().apply { readNullAfterWrite = true }
        val r = DroneSettingsController(p).apply(Field.HEIGHT_LIMIT, 250)
        assertTrue(r is FieldState.Error && r.v == 250)
    }

    @Test fun controller_check_rthAboveHeight_rejected() {
        val current = mapOf<Field, FieldState>(Field.HEIGHT_LIMIT to FieldState.Value(200))
        assertTrue(DroneSettingsController(FakeSettingsPort()).check(Field.RTH_HEIGHT, 220, current) is Check.Rejected)
    }

    @Test fun controller_brake_enablesAllDirections() = runBlocking {
        val p = FakeSettingsPort()
        DroneSettingsController(p).apply(Field.AVOID_TYPE, "BRAKE")
        assertEquals(listOf(Field.AVOID_TYPE to ("BRAKE" as Any)), p.writes)
        assertEquals(AvoidanceDirection.values().map { it to true }.toSet(), p.enabledWrites.toSet())
    }

    @Test fun controller_neverWritesOnLoad() = runBlocking {
        val p = FakeSettingsPort()
        DroneSettingsController(p).loadAll()
        assertTrue(p.writes.isEmpty() && p.enabledWrites.isEmpty())
    }

    @Test fun controller_writeTimeout_isError() = runBlocking {
        val p = FakeSettingsPort().apply { hang = true }
        assertEquals(FieldState.Error("El dron no respondió", null), DroneSettingsController(p, 50).apply(Field.HEIGHT_LIMIT, 250))
    }

    @Test fun controller_writeTimeout_rereadsAndShowsDroneValue() = runTest {
        val p = FakeSettingsPort().apply { values[Field.HEIGHT_LIMIT] = 120; hangWrite = true }
        assertEquals(
            FieldState.Error("El dron no respondió", 120, readBack = true),
            DroneSettingsController(p).apply(Field.HEIGHT_LIMIT, 250),
        )
    }

    @Test fun controller_loadTimeout_isUnavailable() = runBlocking {
        val p = FakeSettingsPort().apply { hang = true }
        val s = DroneSettingsController(p, 20).loadAll()
        assertTrue(s.values.all { it == FieldState.Unavailable })
    }

    @Test fun controller_check_rejectsUnknownEnum() {
        val c = DroneSettingsController(FakeSettingsPort())
        assertTrue(c.check(Field.FAILSAFE, "UNKNOWN", emptyMap()) is Check.Rejected)
        assertTrue(c.check(Field.AVOID_TYPE, "UNKNOWN", emptyMap()) is Check.Rejected)
        assertEquals(Check.Ok, c.check(Field.FAILSAFE, "HOVER", emptyMap()))
        assertEquals(Check.Ok, c.check(Field.AVOID_TYPE, "BYPASS", emptyMap()))
    }

    @Test fun controller_brake_directionFailure_isError() = runBlocking {
        val p = FakeSettingsPort().apply { enableError = Exception("Not supported") }
        assertEquals(FieldState.Error("Not supported", "BRAKE"), DroneSettingsController(p).apply(Field.AVOID_TYPE, "BRAKE"))
    }

    @Test fun controller_blankErrorMessage_fallsBack() = runBlocking {
        val p = FakeSettingsPort().apply { writeError = Exception("") }
        assertEquals(FieldState.Error("Error del dron", null), DroneSettingsController(p).apply(Field.HEIGHT_LIMIT, 250))
    }

    @Test fun controller_check_batteryCrossCheck() {
        val c = DroneSettingsController(FakeSettingsPort())
        val cur = mapOf<Field, FieldState>(Field.BATTERY_LOW to FieldState.Value(30), Field.BATTERY_SERIOUS to FieldState.Value(15))
        assertTrue(c.check(Field.BATTERY_LOW, 10, cur) is Check.Rejected)
        assertEquals(Check.Ok, c.check(Field.BATTERY_LOW, 40, cur))
        assertTrue(c.check(Field.BATTERY_SERIOUS, 30, cur) is Check.Rejected)
        assertEquals(Check.Ok, c.check(Field.BATTERY_SERIOUS, 10, cur))
    }

    @Test fun controller_apply_completesWhenCallerCancelled() = runBlocking {
        val p = FakeSettingsPort().apply { stepDelayMs = 40 }
        val c = DroneSettingsController(p)
        val job = launch { c.apply(Field.AVOID_TYPE, "BRAKE") }
        delay(20) // a media escritura del tipo
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf(Field.AVOID_TYPE to ("BRAKE" as Any)), p.writes)
        assertEquals(AvoidanceDirection.values().map { it to true }.toSet(), p.enabledWrites.toSet())
    }

    @Test fun controller_check_permitAskedOnlyWhenCrossing120() {
        val c = DroneSettingsController(FakeSettingsPort())
        fun at(limit: Int) = mapOf<Field, FieldState>(Field.HEIGHT_LIMIT to FieldState.Value(limit), Field.RTH_HEIGHT to FieldState.Value(60))
        assertEquals(Check.NeedsPermitConfirm, c.check(Field.HEIGHT_LIMIT, 150, at(100)))
        assertEquals(Check.Ok, c.check(Field.HEIGHT_LIMIT, 210, at(150)))
        assertEquals(Check.NeedsPermitConfirm, c.check(Field.HEIGHT_LIMIT, 150, emptyMap()))
        assertEquals(Check.Ok, c.check(Field.HEIGHT_LIMIT, 100, at(210)))
    }
}
