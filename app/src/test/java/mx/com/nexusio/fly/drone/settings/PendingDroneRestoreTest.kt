package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingDroneRestoreTest {

    private class MemStorage(var json: String? = null) : RestoreStorage {
        override fun load(): String? = json
        override fun save(json: String) { this.json = json }
    }

    private class FakePort(
        var serial: String? = "SN1",
        var flying: Boolean? = false,
        var failOn: Set<String> = emptySet()
    ) : DroneRestorePort {
        val writes = mutableListOf<Pair<String, SavedValue>>()
        override suspend fun aircraftSerial(): String? = serial
        override suspend fun isFlying(): Boolean? = flying
        override suspend fun write(settingId: String, value: SavedValue) {
            if (settingId in failOn) throw IllegalStateException("drone error")
            writes += settingId to value
        }
    }

    @Test
    fun store_recordsOnlyFirstPreviousPerSetting() {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("HOVER"))
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        assertEquals(
            listOf(SettingIds.FAILSAFE to SavedValue.EnumV("HOVER")),
            store.pending("SN1")!!.entries
        )
    }

    @Test
    fun store_survivesReload() {
        val storage = MemStorage()
        val a = PendingDroneRestore(storage)
        a.recordIfFirst("SN1", SettingIds.HEIGHT_LIMIT, SavedValue.IntV(120))
        a.recordIfFirst("SN1", SettingIds.RTH_PATH, SavedValue.BoolV(true))
        a.recordIfFirst("SN1", SettingIds.avoidBraking("up"), SavedValue.DoubleV(3.0))
        a.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        val b = PendingDroneRestore(storage)
        assertEquals(a.pending("SN1"), b.pending("SN1"))
        assertEquals("SN1", b.pending("SN1")!!.aircraftSerial)
        assertEquals(4, b.pending("SN1")!!.entries.size)
    }

    @Test
    fun store_otherSerialDoesNotMix() {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("HOVER"))
        store.recordIfFirst("SN2", SettingIds.RTH_HEIGHT, SavedValue.IntV(50))
        val p = store.pending("SN1")!!
        assertEquals("SN1", p.aircraftSerial)
        assertEquals(listOf(SettingIds.FAILSAFE to SavedValue.EnumV("HOVER")), p.entries)
    }

    // ---------- I1: una restauración pendiente por dron ----------

    @Test
    fun store_secondAircraftRecordsWhileFirstPending() {
        val storage = MemStorage()
        val store = PendingDroneRestore(storage)
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("HOVER"))
        store.recordIfFirst("SN2", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        store.recordIfFirst("SN2", SettingIds.RTH_HEIGHT, SavedValue.IntV(50))
        val reloaded = PendingDroneRestore(storage)
        assertEquals(listOf(SettingIds.FAILSAFE to SavedValue.EnumV("HOVER")), reloaded.pending("SN1")!!.entries)
        assertEquals(
            listOf(SettingIds.FAILSAFE to SavedValue.EnumV("GOHOME"), SettingIds.RTH_HEIGHT to SavedValue.IntV(50)),
            reloaded.pending("SN2")!!.entries,
        )
        assertTrue(reloaded.has("SN2", SettingIds.RTH_HEIGHT))
        assertFalse(reloaded.has("SN1", SettingIds.RTH_HEIGHT))
    }

    @Test
    fun store_removeTouchesOnlyThatAircraft() {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("HOVER"))
        store.recordIfFirst("SN2", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        store.remove("SN2", listOf(SettingIds.FAILSAFE))
        assertNull(store.pending("SN2"))
        assertEquals(1, store.pending("SN1")!!.entries.size)
        store.remove("SN1", listOf(SettingIds.FAILSAFE))
        assertTrue(store.isEmpty())
    }

    @Test
    fun store_oldSingleAircraftFormat_parsesEmpty() {
        val old = """{"serial":"SN1","entries":[{"id":"failsafe","t":"e","v":"HOVER"}]}"""
        val store = PendingDroneRestore(MemStorage(old))
        assertTrue(store.isEmpty())
        assertNull(store.pending("SN1"))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(50))
        assertEquals(listOf(SettingIds.RTH_HEIGHT to SavedValue.IntV(50)), store.pending("SN1")!!.entries)
    }

    @Test
    fun restorer_restoresOnlyConnectedAircraft() = runBlocking {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("HOVER"))
        store.recordIfFirst("SN2", SettingIds.RTH_HEIGHT, SavedValue.IntV(50))
        val port = FakePort(serial = "SN2")
        assertEquals(RestoreOutcome.APPLIED, DroneRestorer(store, port, RestoreCoordinator()).restoreIfLanded())
        assertEquals(listOf(SettingIds.RTH_HEIGHT to SavedValue.IntV(50)), port.writes)
        assertNull(store.pending("SN2"))
        assertEquals(1, store.pending("SN1")!!.entries.size)
    }

    @Test
    fun recorder_secondAircraftRecordsWhileFirstPending() = runBlocking {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("HOVER"))
        val recorder = RestoreRecorder(store, RestoreCoordinator()) { "SN2" }
        recorder.change(SettingIds.FAILSAFE, { "GOHOME" }, { }, "HOVER") { SavedValue.EnumV(it) }
        assertEquals(listOf(SettingIds.FAILSAFE to SavedValue.EnumV("GOHOME")), store.pending("SN2")?.entries)
        assertEquals(listOf(SettingIds.FAILSAFE to SavedValue.EnumV("HOVER")), store.pending("SN1")?.entries)
    }

    @Test
    fun store_removeAndEmpty() {
        val store = PendingDroneRestore(MemStorage())
        assertTrue(store.isEmpty())
        assertNull(store.pending("SN1"))
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("HOVER"))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(50))
        store.remove("SN1", listOf(SettingIds.FAILSAFE))
        assertEquals(listOf(SettingIds.RTH_HEIGHT), store.pending("SN1")!!.entries.map { it.first })
        store.remove("SN1", listOf(SettingIds.RTH_HEIGHT))
        assertTrue(store.isEmpty())
    }

    @Test
    fun store_corruptJson_startsEmpty() {
        val store = PendingDroneRestore(MemStorage("{"))
        assertTrue(store.isEmpty())
        assertNull(store.pending("SN1"))
    }

    @Test
    fun restorer_inFlight_doesNothing() = runBlocking {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        val port = FakePort(flying = true)
        assertEquals(RestoreOutcome.IN_FLIGHT, DroneRestorer(store, port, RestoreCoordinator()).restoreIfLanded())
        assertTrue(port.writes.isEmpty())
        assertEquals(1, store.pending("SN1")!!.entries.size)
    }

    @Test
    fun restorer_appliesPendingWhenLanded_afterReload() = runBlocking {
        val storage = MemStorage()
        val first = PendingDroneRestore(storage)
        first.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        first.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        first.recordIfFirst("SN1", SettingIds.RTH_PATH, SavedValue.BoolV(true))
        val store = PendingDroneRestore(storage)
        val port = FakePort(flying = false)
        assertEquals(RestoreOutcome.APPLIED, DroneRestorer(store, port, RestoreCoordinator()).restoreIfLanded())
        assertEquals(
            listOf(
                SettingIds.RTH_PATH to SavedValue.BoolV(true),
                SettingIds.RTH_HEIGHT to SavedValue.IntV(60),
                SettingIds.FAILSAFE to SavedValue.EnumV("GOHOME")
            ),
            port.writes
        )
        assertTrue(store.isEmpty())
        assertTrue(PendingDroneRestore(storage).isEmpty())
    }

    @Test
    fun restorer_limitsRestoredLast() = runBlocking {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.HEIGHT_LIMIT, SavedValue.IntV(120))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        val port = FakePort()
        DroneRestorer(store, port, RestoreCoordinator()).restoreIfLanded()
        assertEquals(
            listOf(SettingIds.FAILSAFE, SettingIds.RTH_HEIGHT, SettingIds.HEIGHT_LIMIT),
            port.writes.map { it.first }
        )
    }

    @Test
    fun restorer_skipsOtherAircraft() = runBlocking {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        val port = FakePort(serial = "SN2")
        assertEquals(RestoreOutcome.OTHER_AIRCRAFT, DroneRestorer(store, port, RestoreCoordinator()).restoreIfLanded())
        assertTrue(port.writes.isEmpty())
        assertEquals(1, store.pending("SN1")!!.entries.size)
    }

    @Test
    fun restorer_partialFailureKeepsFailed() = runBlocking {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        store.recordIfFirst("SN1", SettingIds.HEIGHT_LIMIT, SavedValue.IntV(120))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        val port = FakePort(failOn = setOf(SettingIds.HEIGHT_LIMIT))
        assertEquals(RestoreOutcome.PARTIAL, DroneRestorer(store, port, RestoreCoordinator()).restoreIfLanded())
        assertEquals(listOf(SettingIds.HEIGHT_LIMIT), store.pending("SN1")!!.entries.map { it.first })
    }

    @Test
    fun restorer_unknownFlyingState_doesNothing() = runBlocking {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        val port = FakePort(flying = null)
        assertEquals(RestoreOutcome.NO_DRONE, DroneRestorer(store, port, RestoreCoordinator()).restoreIfLanded())
        assertTrue(port.writes.isEmpty())
        assertFalse(store.isEmpty())
    }

    @Test
    fun restorer_unknownSerial_isNoDrone() = runBlocking {
        val store = PendingDroneRestore(MemStorage())
        store.recordIfFirst("SN1", SettingIds.FAILSAFE, SavedValue.EnumV("GOHOME"))
        val port = FakePort(serial = null)
        assertEquals(RestoreOutcome.NO_DRONE, DroneRestorer(store, port, RestoreCoordinator()).restoreIfLanded())
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun restorer_emptyStore_isNothing() = runBlocking {
        val port = object : DroneRestorePort {
            override suspend fun aircraftSerial(): String? = throw AssertionError("touched")
            override suspend fun isFlying(): Boolean? = throw AssertionError("touched")
            override suspend fun write(settingId: String, value: SavedValue) = throw AssertionError("touched")
        }
        assertEquals(RestoreOutcome.NOTHING, DroneRestorer(PendingDroneRestore(MemStorage()), port, RestoreCoordinator()).restoreIfLanded())
    }

    @Test
    fun settingIds_format() {
        assertEquals("avoid.up.enabled", SettingIds.avoidEnabled("up"))
        assertEquals("avoid.down.braking", SettingIds.avoidBraking("down"))
        assertEquals("avoid.horizontal.warning", SettingIds.avoidWarning("horizontal"))
    }
}
