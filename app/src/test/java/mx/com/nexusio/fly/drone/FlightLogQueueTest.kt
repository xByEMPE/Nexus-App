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

    private val O = "a@x.com"
    private val iso = "2026-12-12T10:00:00Z"

    @Test fun addTwiceGivesTwoPendingWithDistinctIds() {
        val q = FlightLogQueue(Mem())
        val a = q.add(O, 60, iso, "app", null, null, null)
        val b = q.add(O, 30, iso, "app", null, null, null)
        assertNotEquals(a, b)
        assertEquals(2, q.pending(O).length())
    }

    @Test fun ackRemovesOnlyThoseIds() {
        val q = FlightLogQueue(Mem())
        val a = q.add(O, 60, iso, "app", null, null, null)
        q.add(O, 30, iso, "app", null, null, null)
        q.ack(setOf(a))
        assertEquals(1, q.pending(O).length())
    }

    @Test fun pendingSecondsSums() {
        val q = FlightLogQueue(Mem())
        q.add(O, 60, iso, "app", null, null, null)
        q.add(O, 30, iso, "manual", null, null, null)
        assertEquals(90, q.pendingSeconds(O))
    }

    @Test fun survivesRecreationWithSameStorage() {
        val m = Mem()
        FlightLogQueue(m).add(O, 45, iso, "app", "p1", "a1", "SN1")
        val e = FlightLogQueue(m).pending(O).getJSONObject(0)
        assertEquals(45, e.getInt("seconds"))
        assertEquals("p1", e.getString("project_id"))
        assertEquals("a1", e.getString("asset_id"))
        assertEquals("SN1", e.getString("aircraft_serial"))
        assertEquals(iso, e.getString("started_at"))
    }

    @Test fun optionalFieldsAreOmittedWhenNull() {
        val q = FlightLogQueue(Mem())
        q.add(O, 10, iso, "manual", null, null, null)
        val e = q.pending(O).getJSONObject(0)
        assertTrue(!e.has("project_id") && !e.has("asset_id") && !e.has("aircraft_serial"))
    }

    @Test fun invalidEntriesAreDroppedOrCapped() {
        val q = FlightLogQueue(Mem())
        assertEquals("", q.add(O, 0, iso, "app", null, null, null))
        assertEquals("", q.add(O, 10, iso, "bogus", null, null, null))
        assertEquals(0, q.pending(O).length())
        q.add(O, 999_999, iso, "manual", null, null, null)
        assertEquals(86400, q.pendingSeconds(O))
    }

    @Test fun pendingReturnsAtMost200Oldest() {
        val q = FlightLogQueue(Mem())
        val first = q.add(O, 1, iso, "app", null, null, null)
        repeat(250) { q.add(O, 1, iso, "app", null, null, null) }
        assertEquals(200, q.pending(O).length())
        assertEquals(first, q.pending(O).getJSONObject(0).getString("id"))
        assertEquals(251, q.pendingSeconds(O))
    }

    @Test fun corruptStorageIsTreatedAsEmpty() {
        val m = Mem().also { it.v = "not json" }
        assertEquals(0, FlightLogQueue(m).pending(O).length())
    }

    @Test fun pendingFiltersByOwnerAndIncludesOwnerless() {
        val q = FlightLogQueue(Mem())
        q.add("a@x.com", 10, iso, "app", null, null, null)
        q.add("b@x.com", 20, iso, "app", null, null, null)
        q.add("", 40, iso, "manual", null, null, null)
        assertEquals(2, q.pending("a@x.com").length())
        assertEquals(50, q.pendingSeconds("a@x.com"))
        assertEquals(60, q.pendingSeconds("b@x.com"))
        assertEquals(40, q.pendingSeconds("c@x.com"))
    }

    @Test fun ownerIsStrippedFromSentJson() {
        val q = FlightLogQueue(Mem())
        q.add("a@x.com", 10, iso, "app", "p", null, null)
        val e = q.pending("a@x.com").getJSONObject(0)
        assertTrue(!e.has("owner"))
        assertEquals(setOf("id", "seconds", "started_at", "source", "project_id"), e.keys().asSequence().toSet())
    }

    @Test fun ackOfCurrentBatchLeavesOtherOwnersUntouched() {
        val q = FlightLogQueue(Mem())
        q.add("a@x.com", 10, iso, "app", null, null, null)
        q.add("b@x.com", 20, iso, "app", null, null, null)
        q.ack(q.pending("a@x.com").let { p -> (0 until p.length()).map { p.getJSONObject(it).getString("id") }.toSet() })
        assertEquals(0, q.pending("a@x.com").length())
        assertEquals(20, q.pendingSeconds("b@x.com"))
    }

    @Test fun legacyEntriesWithoutOwnerFieldCountAsOwnerless() {
        val m = Mem().also { it.v = "[{\"id\":\"1\",\"seconds\":30,\"started_at\":\"$iso\",\"source\":\"app\"}]" }
        val q = FlightLogQueue(m)
        assertEquals(30, q.pendingSeconds("zz@x.com"))
        assertEquals(1, q.pending("zz@x.com").length())
    }

    @Test fun aircraftSerialIsCleanedLikeTheLicenseLedger() {
        val q = FlightLogQueue(Mem())
        q.add(O, 10, iso, "app", null, null, "   ")
        q.add(O, 10, iso, "app", null, null, "S".repeat(200))
        // 127 letras + un par sustituto: el corte en 128 partiría el par, así que queda en 127.
        q.add(O, 10, iso, "app", null, null, "S".repeat(127) + "\uD83D\uDE00" + "X")
        val p = q.pending(O)
        assertEquals(false, p.getJSONObject(0).has("aircraft_serial"))
        assertEquals("S".repeat(128), p.getJSONObject(1).getString("aircraft_serial"))
        assertEquals("S".repeat(127), p.getJSONObject(2).getString("aircraft_serial"))
    }
}
