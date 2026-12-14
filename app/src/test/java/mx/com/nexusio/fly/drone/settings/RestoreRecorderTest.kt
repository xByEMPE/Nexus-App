package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreRecorderTest {
    private class Mem : RestoreStorage {
        var s: String? = null
        override fun load() = s
        override fun save(json: String) { s = json }
    }

    private enum class E { UNKNOWN, A }

    private val store = PendingDroneRestore(Mem())

    @Test
    fun serialUnknown_noRecord_writeHappens() = runBlocking {
        val r = RestoreRecorder(store, RestoreCoordinator()) { null }
        var written: Int? = null
        r.change("x", { 5 }, { written = it }, 9) { SavedValue.IntV(it) }
        assertTrue(store.isEmpty())
        assertEquals(9, written)
    }

    @Test
    fun serialRetriedAfterFailure() = runBlocking {
        var serial: String? = ""
        val r = RestoreRecorder(store, RestoreCoordinator()) { serial }
        r.change("x", { 5 }, { }, 9) { SavedValue.IntV(it) }
        assertNull(store.pending("S1"))
        serial = "S1"
        r.change("x", { 5 }, { }, 9) { SavedValue.IntV(it) }
        assertEquals("S1", store.pending("S1")?.aircraftSerial)
    }

    @Test
    fun unknownEnum_notRecorded() = runBlocking {
        val r = RestoreRecorder(store, RestoreCoordinator()) { "S1" }
        var written = false
        r.change("e", { E.UNKNOWN }, { written = true }, E.A) { RestoreRecorder.enumSaved(it) }
        assertNull(store.pending("S1"))
        assertTrue(written)
    }

    @Test
    fun firstRecordThenWriteFails_idRemoved() = runBlocking {
        val r = RestoreRecorder(store, RestoreCoordinator()) { "S1" }
        try {
            r.change("x", { 5 }, { throw IllegalStateException("no") }, 9) { SavedValue.IntV(it) }
            throw AssertionError("debía lanzar")
        } catch (_: IllegalStateException) {
        }
        assertNull(store.pending("S1"))
    }

    @Test
    fun alreadyPendingEntry_keptWhenWriteFails() = runBlocking {
        store.recordIfFirst("S1", "x", SavedValue.IntV(1))
        val r = RestoreRecorder(store, RestoreCoordinator()) { "S1" }
        try {
            r.change("x", { 5 }, { throw IllegalStateException("no") }, 9) { SavedValue.IntV(it) }
        } catch (_: IllegalStateException) {
        }
        assertEquals(listOf("x" to SavedValue.IntV(1)), store.pending("S1")?.entries)
    }

    @Test
    fun secondCallSameId_noRead() = runBlocking {
        val r = RestoreRecorder(store, RestoreCoordinator()) { "S1" }
        var reads = 0
        r.change("x", { reads++; 5 }, { }, 9) { SavedValue.IntV(it) }
        r.change("x", { reads++; 6 }, { }, 10) { SavedValue.IntV(it) }
        assertEquals(1, reads)
        assertEquals(listOf("x" to SavedValue.IntV(5)), store.pending("S1")?.entries)
    }
}
