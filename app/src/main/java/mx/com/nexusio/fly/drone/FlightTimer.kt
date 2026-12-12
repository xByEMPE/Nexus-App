package mx.com.nexusio.fly.drone

/** Un tramo despegue->aterrizaje. */
data class FlightSegment(val startedAtMs: Long, val seconds: Int)

/** Convierte los cambios de `KeyIsFlying` en tramos de vuelo. Puro: el reloj se inyecta. No es seguro entre hilos por sí solo. */
class FlightTimer(private val now: () -> Long) {
    private var startedAt: Long? = null

    fun onFlying(isFlying: Boolean): FlightSegment? =
        if (isFlying) {
            if (startedAt == null) startedAt = now()
            null
        } else {
            close()
        }

    /** Cierra un tramo abierto (pantalla que se cierra en el aire). Tramos de menos de 1 s se descartan. */
    fun close(): FlightSegment? {
        val start = startedAt ?: return null
        startedAt = null
        val seconds = ((now() - start) / 1000L).toInt()
        return if (seconds >= 1) FlightSegment(start, seconds) else null
    }
}
