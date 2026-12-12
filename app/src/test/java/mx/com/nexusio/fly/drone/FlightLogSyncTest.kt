package mx.com.nexusio.fly.drone

import mx.com.nexusio.fly.ui.AppApiException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class FlightLogSyncTest {
    private class Mem : FlightLogQueue.KeyValue {
        var v: String? = null
        override fun get() = v
        override fun put(v: String) { this.v = v }
    }

    private val iso = "2026-12-12T10:00:00Z"
    private fun ok(sec: Long) = JSONObject().put("applied", 1).put("duplicates", 0).put("flight_seconds", sec)

    @Test fun successAcksAllAndReturnsServerSeconds() {
        val q = FlightLogQueue(Mem())
        q.add(10, iso, "app", null, null, null); q.add(20, iso, "app", null, null, null)
        val r = FlightLogSync.run(q, { ok(3600) }, {})
        assertEquals(3600L, r)
        assertEquals(0, q.pending().length())
    }

    @Test fun networkErrorKeepsQueue() {
        val q = FlightLogQueue(Mem())
        q.add(10, iso, "app", null, null, null)
        try { FlightLogSync.run(q, { throw IOException("x") }, {}); throw AssertionError("no throw") } catch (_: IOException) { }
        assertEquals(1, q.pending().length())
    }

    @Test fun badEntryIsDroppedAndGoodOnesSurviveAsAcked() {
        val q = FlightLogQueue(Mem())
        q.add(10, iso, "app", null, null, null)
        val bad = q.add(20, iso, "app", "badproj", null, null)
        q.add(30, iso, "app", null, null, null)
        val dropped = mutableListOf<String>()
        val sent = mutableListOf<Int>()
        val r = FlightLogSync.run(q, { arr: JSONArray ->
            sent.add(arr.length())
            for (i in 0 until arr.length()) if (arr.getJSONObject(i).has("project_id")) throw AppApiException(400)
            ok(99)
        }, { dropped.add(it) })
        assertEquals(99L, r)
        assertEquals(listOf(bad), dropped)
        assertEquals(0, q.pending().length())
        assertEquals(listOf(3, 1, 1, 1), sent)
    }

    @Test fun otherServerErrorsStopAndKeepQueue() {
        val q = FlightLogQueue(Mem())
        q.add(10, iso, "app", null, null, null)
        try { FlightLogSync.run(q, { throw AppApiException(500) }, {}); throw AssertionError("no throw") } catch (_: AppApiException) { }
        assertEquals(1, q.pending().length())
    }

    @Test fun emptyQueueDoesNothing() {
        assertNull(FlightLogSync.run(FlightLogQueue(Mem()), { throw AssertionError("called") }, {}))
    }

    @Test fun drainsMoreThanOneBatch() {
        val q = FlightLogQueue(Mem())
        repeat(250) { q.add(1, iso, "app", null, null, null) }
        var calls = 0
        FlightLogSync.run(q, { calls++; ok(250) }, {})
        assertEquals(2, calls)
        assertEquals(0, q.pending().length())
    }
}
