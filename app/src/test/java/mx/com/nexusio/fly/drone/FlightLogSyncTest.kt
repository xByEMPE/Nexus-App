package mx.com.nexusio.fly.drone

import mx.com.nexusio.fly.ui.AppApiException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class FlightLogSyncTest {
    private class Mem : FlightLogQueue.KeyValue {
        var v: String? = null
        override fun get() = v
        override fun put(v: String) { this.v = v }
    }

    private val O = "a@x.com"
    private val iso = "2026-12-12T10:00:00Z"
    private fun ok(sec: Long) = JSONObject().put("applied", 1).put("duplicates", 0).put("flight_seconds", sec)

    @Test fun successAcksAllAndReturnsServerSeconds() {
        val q = FlightLogQueue(Mem())
        q.add(O, 10, iso, "app", null, null, null); q.add(O, 20, iso, "app", null, null, null)
        val r = FlightLogSync.run(q, O, { ok(3600) }, {})
        assertEquals(3600L, r)
        assertEquals(0, q.pending(O).length())
    }

    @Test fun networkErrorKeepsQueue() {
        val q = FlightLogQueue(Mem())
        q.add(O, 10, iso, "app", null, null, null)
        try { FlightLogSync.run(q, O, { throw IOException("x") }, {}); throw AssertionError("no throw") } catch (_: IOException) { }
        assertEquals(1, q.pending(O).length())
    }

    @Test fun badEntryIsDroppedAndGoodOnesSurviveAsAcked() {
        val q = FlightLogQueue(Mem())
        q.add(O, 10, iso, "app", null, null, null)
        val bad = q.add(O, 20, iso, "app", null, null, null)
        q.add(O, 30, iso, "app", null, null, null)
        val dropped = mutableListOf<String>()
        val sent = mutableListOf<Int>()
        val r = FlightLogSync.run(q, O, { arr: JSONArray ->
            sent.add(arr.length())
            for (i in 0 until arr.length()) if (arr.getJSONObject(i).getInt("seconds") == 20) throw AppApiException(400)
            ok(99)
        }, { dropped.add(it) })
        assertEquals(99L, r)
        assertEquals(listOf(bad), dropped)
        assertEquals(0, q.pending(O).length())
        // Sin referencias que quitar no hay segundo intento.
        assertEquals(listOf(3, 1, 1, 1), sent)
    }

    @Test fun badReferenceIsRetriedOnceWithoutReferencesKeepingTheId() {
        val q = FlightLogQueue(Mem())
        q.add(O, 10, iso, "app", null, null, null)
        val ref = q.add(O, 20, iso, "app", "badproj", "badasset", "SN-1")
        val dropped = mutableListOf<String>()
        val singles = mutableListOf<JSONObject>()
        val r = FlightLogSync.run(q, O, { arr: JSONArray ->
            if (arr.length() == 1) singles.add(JSONObject(arr.getJSONObject(0).toString()))
            for (i in 0 until arr.length()) if (arr.getJSONObject(i).has("project_id")) throw AppApiException(400)
            ok(30)
        }, { dropped.add(it) })
        assertEquals(30L, r)
        assertEquals(emptyList<String>(), dropped)
        assertEquals(0, q.pending(O).length())
        // 1 de la entrada buena + 2 de la mala (con y sin referencias).
        assertEquals(3, singles.size)
        val retried = singles.last()
        assertEquals(ref, retried.getString("id"))
        assertEquals(20, retried.getInt("seconds"))
        assertFalse(retried.has("project_id"))
        assertFalse(retried.has("asset_id"))
        assertFalse(retried.has("aircraft_serial"))
    }

    @Test fun badReferenceStillRejectedWithoutReferencesIsDropped() {
        val q = FlightLogQueue(Mem())
        val bad = q.add(O, 20, iso, "app", "badproj", null, null)
        val dropped = mutableListOf<String>()
        var calls = 0
        FlightLogSync.run(q, O, { calls++; throw AppApiException(400) }, { dropped.add(it) })
        assertEquals(listOf(bad), dropped)
        assertEquals(0, q.pending(O).length())
        // Lote, la entrada sola y un único reintento sin referencias.
        assertEquals(3, calls)
    }

    @Test fun otherServerErrorsStopAndKeepQueue() {
        val q = FlightLogQueue(Mem())
        q.add(O, 10, iso, "app", null, null, null)
        try { FlightLogSync.run(q, O, { throw AppApiException(500) }, {}); throw AssertionError("no throw") } catch (_: AppApiException) { }
        assertEquals(1, q.pending(O).length())
    }

    @Test fun emptyQueueDoesNothing() {
        assertNull(FlightLogSync.run(FlightLogQueue(Mem()), O, { throw AssertionError("called") }, {}))
    }

    @Test fun drainsMoreThanOneBatch() {
        val q = FlightLogQueue(Mem())
        repeat(250) { q.add(O, 1, iso, "app", null, null, null) }
        var calls = 0
        FlightLogSync.run(q, O, { calls++; ok(250) }, {})
        assertEquals(2, calls)
        assertEquals(0, q.pending(O).length())
    }

    @Test fun syncSendsOnlyOwnerAndOwnerlessWithoutOwnerField() {
        val q = FlightLogQueue(Mem())
        q.add("a@x.com", 10, iso, "app", null, null, null)
        q.add("b@x.com", 20, iso, "app", null, null, null)
        q.add("", 30, iso, "manual", null, null, null)
        var seen: JSONArray? = null
        FlightLogSync.run(q, "a@x.com", { seen = it; ok(1) }, {})
        assertEquals(2, seen!!.length())
        for (i in 0 until seen!!.length()) assertEquals(false, seen!!.getJSONObject(i).has("owner"))
        assertEquals(20, q.pendingSeconds("b@x.com"))
        assertEquals(0, q.pending("a@x.com").length())
    }
}
