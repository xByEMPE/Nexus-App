package mx.com.nexusio.fly.drone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlightLogQueueTest {
    private class Mem : FlightLogQueue.KeyValue {
        var v: String? = null
        override fun get() = v
        override fun put(v: String) { this.v = v }
    }

    private val iso = "2026-12-12T10:00:00Z"

    @Test fun addTwiceGivesTwoPendingWithDistinctIds() {
        val q = FlightLogQueue(Mem())
        val a = q.add(60, iso, "app", null, null, null)
        val b = q.add(30, iso, "app", null, null, null)
        assertNotEquals(a, b)
        assertEquals(2, q.pending().length())
    }

    @Test fun ackRemovesOnlyThoseIds() {
        val q = FlightLogQueue(Mem())
        val a = q.add(60, iso, "app", null, null, null)
        q.add(30, iso, "app", null, null, null)
        q.ack(setOf(a))
        assertEquals(1, q.pending().length())
    }

    @Test fun pendingSecondsSums() {
        val q = FlightLogQueue(Mem())
        q.add(60, iso, "app", null, null, null)
        q.add(30, iso, "manual", null, null, null)
        assertEquals(90, q.pendingSeconds())
    }

    @Test fun survivesRecreationWithSameStorage() {
        val m = Mem()
        FlightLogQueue(m).add(45, iso, "app", "p1", "a1", "SN1")
        val e = FlightLogQueue(m).pending().getJSONObject(0)
        assertEquals(45, e.getInt("seconds"))
        assertEquals("p1", e.getString("project_id"))
        assertEquals("a1", e.getString("asset_id"))
        assertEquals("SN1", e.getString("aircraft_serial"))
        assertEquals(iso, e.getString("started_at"))
    }

    @Test fun optionalFieldsAreOmittedWhenNull() {
        val q = FlightLogQueue(Mem())
        q.add(10, iso, "manual", null, null, null)
        val e = q.pending().getJSONObject(0)
        assertTrue(!e.has("project_id") && !e.has("asset_id") && !e.has("aircraft_serial"))
    }

    @Test fun invalidEntriesAreDroppedOrCapped() {
        val q = FlightLogQueue(Mem())
        assertEquals("", q.add(0, iso, "app", null, null, null))
        assertEquals("", q.add(10, iso, "bogus", null, null, null))
        assertEquals(0, q.pending().length())
        q.add(999_999, iso, "manual", null, null, null)
        assertEquals(86400, q.pendingSeconds())
    }

    @Test fun pendingReturnsAtMost200Oldest() {
        val q = FlightLogQueue(Mem())
        val first = q.add(1, iso, "app", null, null, null)
        repeat(250) { q.add(1, iso, "app", null, null, null) }
        assertEquals(200, q.pending().length())
        assertEquals(first, q.pending().getJSONObject(0).getString("id"))
        assertEquals(251, q.pendingSeconds())
    }

    @Test fun corruptStorageIsTreatedAsEmpty() {
        val m = Mem().also { it.v = "not json" }
        assertEquals(0, FlightLogQueue(m).pending().length())
    }
}
