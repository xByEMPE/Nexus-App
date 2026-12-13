package mx.com.nexusio.fly.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class PresenceReporterTest {

    private class MemoryStore : PresenceReporter.Store {
        val times = mutableMapOf<String, Long>()
        override fun lastReportAt(email: String) = times[email] ?: 0L
        override fun setLastReportAt(email: String, millis: Long) { times[email] = millis }
    }

    private val minute = 60_000L
    private var now = 1_000_000_000L
    private var calls = 0
    private val store = MemoryStore()
    private val reporter = PresenceReporter(store) { now }

    private fun report(email: String = "piloto@nexus.mx", send: () -> Unit = { calls++ }) =
        reporter.reportIfDue(email, send)

    @Test
    fun callsThenWaitsFifteenMinutesThenCallsAgain() {
        report()
        assertEquals(1, calls)
        now += 14 * minute
        report()
        assertEquals(1, calls)
        now += minute
        report()
        assertEquals(2, calls)
    }

    @Test
    fun anotherAccountIsNotThrottledByThePreviousOne() {
        report("a@nexus.mx")
        report("b@nexus.mx")
        assertEquals(2, calls)
    }

    @Test
    fun withoutNetworkItRetriesOnTheNextCall() {
        report { throw IOException("sin red") }
        report()
        assertEquals(1, calls)
    }

    @Test
    fun serverErrorIsSwallowedAndCountsAsAnAttempt() {
        // Un servidor viejo sin la RPC responde 404: no se insiste en cada onResume.
        report { throw AppApiException(404) }
        report()
        assertEquals(0, calls)
    }

    @Test
    fun clockGoingBackwardsDoesNotSuppressPresence() {
        report()
        assertEquals(1, calls)
        // El reloj del teléfono se atrasa una hora: el último intento queda en el futuro.
        now -= 60 * minute
        report()
        assertEquals(2, calls)
        // Desde la nueva hora vuelve a contar el plazo normal.
        now += 14 * minute
        report()
        assertEquals(2, calls)
    }

    @Test
    fun theSameAccountTypedDifferentlySharesTheThrottle() {
        report("Piloto@Nexus.mx ")
        report(" piloto@nexus.MX")
        assertEquals(1, calls)
        assertEquals(setOf("piloto@nexus.mx"), store.times.keys)
    }

    @Test
    fun deviceNameDoesNotRepeatTheManufacturer() {
        assertEquals("Google Pixel 7", PresenceReporter.deviceName("Google", "Pixel 7"))
        assertEquals("samsung SM-G991B", PresenceReporter.deviceName("samsung", "SM-G991B"))
        assertEquals("DJI RC Plus", PresenceReporter.deviceName("DJI", "DJI RC Plus"))
        assertEquals("DJI RC Plus", PresenceReporter.deviceName("dji", "DJI RC Plus"))
        assertEquals("Pixel 7", PresenceReporter.deviceName("", "Pixel 7"))
    }
}
