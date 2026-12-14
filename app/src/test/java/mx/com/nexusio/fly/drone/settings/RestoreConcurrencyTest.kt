package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Restauración y grabación a la vez (C1) y sin respuesta del dron (I4). Todo con tiempo virtual: las puertas
 * (CompletableDeferred) fuerzan el orden de cada intercalado y `withTimeout(60 s)` virtual corta un cuelgue.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RestoreConcurrencyTest {

    private class Mem(var s: String? = null) : RestoreStorage {
        override fun load() = s
        override fun save(json: String) { s = json }
    }

    /** Dron simulado: [values] es lo que tiene puesto; una escritura con puerta espera a [open]. */
    private class FakeDronePort(val values: HashMap<String, SavedValue>) : DroneRestorePort {
        var serial: String? = "SN1"
        var flying: Boolean? = false
        var hangFlying = false
        var hangSerial = false
        var flyingThrows: Exception? = null
        val hangWrites = HashSet<String>()
        val writes = ArrayList<String>()
        private val gates = HashMap<String, CompletableDeferred<Unit>>()

        fun gate(id: String) { gates[id] = CompletableDeferred() }
        fun open(id: String) { gates.getValue(id).complete(Unit) }

        override suspend fun aircraftSerial(): String? { if (hangSerial) awaitCancellation(); return serial }
        override suspend fun isFlying(): Boolean? {
            flyingThrows?.let { throw it }
            if (hangFlying) awaitCancellation()
            return flying
        }
        override suspend fun write(settingId: String, value: SavedValue) {
            gates[settingId]?.await()
            if (settingId in hangWrites) awaitCancellation()
            writes += settingId
            values[settingId] = value
        }
    }

    private val fs = SettingIds.FAILSAFE
    private fun ev(n: String) = SavedValue.EnumV(n)

    private val coord = RestoreCoordinator()
    private val mem = Mem()
    private val store = PendingDroneRestore(mem)
    private val drone = HashMap<String, SavedValue>()
    private val port = FakeDronePort(drone)
    private val restorer = DroneRestorer(store, port, coord)

    private suspend fun RestoreRecorder.set(id: String, value: SavedValue, write: suspend (SavedValue) -> Unit = { drone[id] = it }) =
        change(id, read = { drone[id] }, write = write, value = value) { it }

    // ---------- C1: cerrojo ----------

    @Test
    fun restoreInterleavedWithRecorder_recorderEntrySurvives() = runTest {
        drone[fs] = ev("HOVER")                       // valor de la misión anterior aún en el dron
        store.recordIfFirst("SN1", fs, ev("GOHOME"))  // el del piloto, pendiente
        port.gate(fs)
        val restore = async { restorer.restoreIfLanded() }
        runCurrent()                                  // restauración detenida escribiendo FAILSAFE
        val recorder = RestoreRecorder(store, coord) { "SN1" }
        launch { recorder.set(fs, ev("HOVER")) }      // la nueva misión fija su failsafe
        runCurrent()
        port.open(fs)
        advanceUntilIdle()

        assertEquals(RestoreOutcome.APPLIED, restore.await())
        assertEquals(ev("HOVER"), drone[fs])                                  // rige el valor de la misión
        assertEquals(listOf(fs to ev("GOHOME")), store.pending("SN1")?.entries)    // y queda para restaurar
    }

    @Test
    fun restoreRacingRecord_missionChangeIsNotLost() = runTest {
        drone[fs] = ev("GOHOME")
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        drone[SettingIds.RTH_HEIGHT] = SavedValue.IntV(90)
        val writeGate = CompletableDeferred<Unit>()
        val recorder = RestoreRecorder(store, coord) { "SN1" }
        launch { recorder.set(fs, ev("HOVER")) { writeGate.await(); drone[fs] = it } }
        runCurrent()                                  // grabado FAILSAFE=GOHOME, escritura en curso
        val restore = async { restorer.restoreIfLanded() }
        runCurrent()
        writeGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(RestoreOutcome.APPLIED, restore.await())
        // La restauración esperó a la grabación: deshizo ambas y no quedó nada sin seguimiento.
        assertEquals(ev("GOHOME"), drone[fs])
        assertEquals(SavedValue.IntV(60), drone[SettingIds.RTH_HEIGHT])
        assertTrue(store.isEmpty())
    }

    // ---------- C1: misión activa ----------

    @Test
    fun restoreWhileLeaseHeld_missionActive_noWrites() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        coord.acquireMission()
        assertEquals(RestoreOutcome.MISSION_ACTIVE, restorer.restoreIfLanded())
        assertTrue(port.writes.isEmpty())
        assertEquals(1, store.pending("SN1")!!.entries.size)
    }

    @Test
    fun newActivityLease_survivesOldActivityRelease() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        val old = coord.acquireMission()
        val new = coord.acquireMission()   // Android puede crear la nueva antes de destruir la vieja
        old.release()
        old.release()                      // soltar dos veces no suelta la de otra pantalla
        assertTrue(coord.missionActive)
        assertEquals(RestoreOutcome.MISSION_ACTIVE, restorer.restoreIfLanded())
        new.release()
        assertFalse(coord.missionActive)
        assertEquals(RestoreOutcome.APPLIED, restorer.restoreIfLanded())
    }

    @Test
    fun leaseAcquiredMidRestore_stopsFurtherWrites_restStaysPending() = runTest {
        store.recordIfFirst("SN1", SettingIds.HEIGHT_LIMIT, SavedValue.IntV(120))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        port.gate(fs)                                  // primera escritura (orden inverso): FAILSAFE, detenida
        val restore = async { restorer.restoreIfLanded() }
        runCurrent()
        coord.acquireMission()                         // se abre otra misión entre dos escrituras
        port.open(fs)
        advanceUntilIdle()

        assertEquals(RestoreOutcome.MISSION_ACTIVE, restore.await())
        assertEquals(listOf(fs), port.writes)          // la que ya estaba en curso termina; ninguna más
        assertEquals(
            listOf(SettingIds.HEIGHT_LIMIT, SettingIds.RTH_HEIGHT),
            store.pending("SN1")?.entries?.map { it.first },
        )
    }

    // ---------- C1: la tienda manda, no la memoria del recorder ----------

    @Test
    fun storeCorrupted_recorderRecordsAgain() = runTest {
        val recorder = RestoreRecorder(store, coord) { "SN1" }
        drone["x"] = SavedValue.IntV(5)
        recorder.set("x", SavedValue.IntV(9))
        mem.s = "{"                                   // archivo dañado: se lee vacío
        recorder.set("x", SavedValue.IntV(10))
        assertEquals(listOf("x" to SavedValue.IntV(9)), store.pending("SN1")?.entries)
    }

    @Test
    fun restoredId_isRecordedAgainByTheSameRecorder() = runTest {
        val recorder = RestoreRecorder(store, coord) { "SN1" }
        drone[fs] = ev("GOHOME")
        recorder.set(fs, ev("HOVER"))
        assertEquals(RestoreOutcome.APPLIED, restorer.restoreIfLanded())
        assertEquals(ev("GOHOME"), drone[fs])
        recorder.set(fs, ev("HOVER"))
        assertEquals(listOf(fs to ev("GOHOME")), store.pending("SN1")?.entries)
    }

    // ---------- C1 (d): la restauración termina aunque se cancele quien la pidió ----------

    @Test
    fun callerCancelled_restoreStillFinishesAndClears() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        drone[fs] = ev("HOVER")
        port.gate(fs)
        val job = launch { restorer.restoreIfLanded() }
        runCurrent()
        job.cancel()
        port.open(fs)
        advanceUntilIdle()
        assertEquals(ev("GOHOME"), drone[fs])
        assertTrue(store.isEmpty())
    }

    @Test
    fun recorderCancelledMidWrite_keepsRecord() = runTest {
        drone[fs] = ev("GOHOME")
        val recorder = RestoreRecorder(store, coord) { "SN1" }
        val job = launch { recorder.set(fs, ev("HOVER")) { awaitCancellation() } }
        runCurrent()
        job.cancel()
        advanceUntilIdle()
        // La escritura pudo llegar al dron: el valor previo se conserva para restaurarlo.
        assertEquals(listOf(fs to ev("GOHOME")), store.pending("SN1")?.entries)
    }

    // ---------- R2: orden ----------

    @Test
    fun limitsRestoredLast_inReverseOrderAmongThemselves() = runTest {
        store.recordIfFirst("SN1", SettingIds.HEIGHT_LIMIT, SavedValue.IntV(120))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        store.recordIfFirst("SN1", SettingIds.DISTANCE_LIMIT, SavedValue.IntV(500))
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        store.recordIfFirst("SN1", SettingIds.DISTANCE_LIMIT_ENABLED, SavedValue.BoolV(true))
        store.recordIfFirst("SN1", SettingIds.avoidBraking("up"), SavedValue.DoubleV(3.0))
        assertEquals(RestoreOutcome.APPLIED, restorer.restoreIfLanded())
        assertEquals(
            listOf(
                SettingIds.avoidBraking("up"), fs, SettingIds.RTH_HEIGHT,
                SettingIds.DISTANCE_LIMIT_ENABLED, SettingIds.DISTANCE_LIMIT, SettingIds.HEIGHT_LIMIT,
            ),
            port.writes,
        )
    }

    // ---------- I4: tiempos de espera ----------

    @Test
    fun isFlyingNoAnswer_isNoDrone() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        port.hangFlying = true
        assertEquals(RestoreOutcome.NO_DRONE, withTimeout(60_000) { restorer.restoreIfLanded() })
        assertFalse(store.isEmpty())
    }

    @Test
    fun serialNoAnswer_isNoDrone() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        port.hangSerial = true
        assertEquals(RestoreOutcome.NO_DRONE, withTimeout(60_000) { restorer.restoreIfLanded() })
        assertTrue(port.writes.isEmpty())
    }

    @Test
    fun writeNoAnswer_isPartial_othersApplied() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        port.hangWrites += fs
        assertEquals(RestoreOutcome.PARTIAL, withTimeout(60_000) { restorer.restoreIfLanded() })
        assertEquals(listOf(SettingIds.RTH_HEIGHT), port.writes)
        assertEquals(listOf(fs), store.pending("SN1")?.entries?.map { it.first })
    }

    @Test
    fun recorderWriteNoAnswer_throwsTimeout_keepsRecord_releasesLock() = runTest {
        drone[fs] = ev("GOHOME")
        val recorder = RestoreRecorder(store, coord) { "SN1" }
        val error = runCatching { withTimeout(60_000) { recorder.set(fs, ev("HOVER")) { awaitCancellation() } } }
            .exceptionOrNull()
        assertTrue("$error", error is DroneTimeoutException)
        assertEquals(listOf(fs to ev("GOHOME")), store.pending("SN1")?.entries)
        // El cerrojo quedó libre: una restauración puede correr.
        assertEquals(RestoreOutcome.APPLIED, withTimeout(60_000) { restorer.restoreIfLanded() })
    }

    @Test
    fun recorderReadNoAnswer_writesWithoutRecord() = runTest {
        val recorder = RestoreRecorder(store, coord) { "SN1" }
        withTimeout(60_000) {
            recorder.change(fs, read = { awaitCancellation() }, write = { drone[fs] = it }, value = ev("HOVER")) { it }
        }
        assertEquals(ev("HOVER"), drone[fs])
        assertNull(store.pending("SN1"))
    }

    @Test
    fun recorderSerialNoAnswer_writes_logsAndFlags() = runTest {
        val logs = ArrayList<String>()
        val recorder = RestoreRecorder(store, coord, log = { logs += it }) { awaitCancellation() }
        drone[fs] = ev("GOHOME")
        withTimeout(60_000) { recorder.set(fs, ev("HOVER")) }
        assertEquals(ev("HOVER"), drone[fs])
        assertNull(store.pending("SN1"))
        assertTrue(recorder.serialMissed)
        assertEquals(1, logs.size)
    }

    // ---------- I2: un cambio del piloto en Ajustes deja de estar pendiente ----------

    @Test
    fun manualChange_saved_clearsThoseIdsForConnectedAircraftOnly() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        store.recordIfFirst("SN2", fs, ev("LANDING"))
        val r = restorer.manualChange(setOf(fs), change = { "ok" }, succeeded = { true })
        assertEquals(ManualChange("ok", pendingLeft = true), r)
        assertEquals(listOf(SettingIds.RTH_HEIGHT), store.pending("SN1")?.entries?.map { it.first })
        assertEquals(listOf(fs to ev("LANDING")), store.pending("SN2")?.entries)
        val r2 = restorer.manualChange(setOf(SettingIds.RTH_HEIGHT), change = { 1 }, succeeded = { true })
        assertFalse(r2.pendingLeft)
        assertNull(store.pending("SN1"))
    }

    @Test
    fun manualChange_failed_keepsPending() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        val r = restorer.manualChange(setOf(fs), change = { "error" }, succeeded = { false })
        assertTrue(r.pendingLeft)
        assertEquals(listOf(fs to ev("GOHOME")), store.pending("SN1")?.entries)
    }

    @Test
    fun manualChange_serialNoAnswer_keepsPending_stillReturns() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        port.hangSerial = true
        val r = withTimeout(60_000) { restorer.manualChange(setOf(fs), change = { "ok" }, succeeded = { true }) }
        assertEquals("ok", r.result)
        assertTrue(r.pendingLeft)
        assertEquals(1, store.pending("SN1")?.entries?.size)
    }

    @Test
    fun manualChange_waitsForRunningRestore_pilotValueWins() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        store.recordIfFirst("SN1", SettingIds.RTH_HEIGHT, SavedValue.IntV(60))
        port.gate(SettingIds.RTH_HEIGHT)             // restauración: primero RTH (orden inverso), detenida ahí
        val restore = async { restorer.restoreIfLanded() }
        runCurrent()
        val manual = async {
            restorer.manualChange(setOf(fs), change = { drone[fs] = ev("LANDING"); "ok" }, succeeded = { true })
        }
        runCurrent()
        port.open(SettingIds.RTH_HEIGHT)
        advanceUntilIdle()
        assertEquals(RestoreOutcome.APPLIED, restore.await())
        assertEquals("ok", manual.await().result)
        assertEquals(ev("LANDING"), drone[fs])       // lo que eligió el piloto queda en el dron
        assertTrue(store.isEmpty())
    }

    // ---------- M2 ----------

    @Test
    fun cancellationFromPortRead_isRethrown() = runTest {
        store.recordIfFirst("SN1", fs, ev("GOHOME"))
        port.flyingThrows = CancellationException("cancelado")
        val error = runCatching { restorer.restoreIfLanded() }.exceptionOrNull()
        assertTrue("$error", error is CancellationException)
    }
}
