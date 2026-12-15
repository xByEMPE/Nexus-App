package mx.com.nexusio.fly.drone.onestop

import dji.v5.manager.aircraft.rtk.RTKCenter
import dji.v5.manager.aircraft.rtk.RTKSystemState
import dji.v5.manager.aircraft.rtk.RTKSystemStateListener

/** Lo que el dron informa de su RTK. */
data class RtkStatus(val enabled: Boolean, val connected: Boolean, val healthy: Boolean) {
    val usable get() = enabled && connected && healthy
}

enum class RtkDecision(val usesRtkMargins: Boolean) {
    /** El piloto no activó la opción: holguras amplias. */
    OFF(false),
    /** Opción activada y RTK confirmado por el dron: holguras cortas. */
    CONFIRMED(true),
    /** Opción activada pero el dron no confirma el RTK: holguras amplias y aviso al piloto. */
    NOT_CONFIRMED(false),
}

/**
 * Holguras del plan según el RTK. Las cortas (dron hasta ~5.5 m de la pala) exigen las dos cosas: que el piloto lo pida
 * y que el dron confirme el RTK al planificar. Si después se pierde, la misión se pausa: a esa distancia la deriva del
 * GNSS normal ya no cabe en el margen.
 */
object RtkMode {
    fun decide(optIn: Boolean, status: RtkStatus?): RtkDecision = when {
        !optIn -> RtkDecision.OFF
        status?.usable == true -> RtkDecision.CONFIRMED
        else -> RtkDecision.NOT_CONFIRMED
    }

    fun shouldPause(planUsesRtk: Boolean, status: RtkStatus?): Boolean = planUsesRtk && status?.usable != true
}

/** Último estado del RTK informado por el SDK de DJI (null hasta el primer aviso). */
class DjiRtkMonitor {
    @Volatile var status: RtkStatus? = null
        private set

    private val listener = RTKSystemStateListener { s: RTKSystemState ->
        status = RtkStatus(s.isRTKEnabled, s.rtkConnected, s.rtkHealthy)
    }

    fun start() = runCatching { RTKCenter.getInstance().addRTKSystemStateListener(listener) }
    fun stop() = runCatching { RTKCenter.getInstance().removeRTKSystemStateListener(listener) }
}
