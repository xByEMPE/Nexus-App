package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Espera máxima a cada respuesta del dron en la restauración y en la grabación de valores previos. */
const val DRONE_TIMEOUT_MS = 5_000L

/** El dron no respondió a una escritura dentro de [DRONE_TIMEOUT_MS]. No es una cancelación: quien llama la trata como fallo. */
class DroneTimeoutException : Exception("El dron no respondió")

/**
 * Coordina, para todo el proceso, quién toca los ajustes que una misión cambia (hay una sola instancia:
 * [DroneRestoreProvider.coordinator]):
 * - **cerrojo**: la restauración entera, cada «leer previo → grabar → escribir» de una misión y cada cambio del piloto en
 *   Ajustes van de uno en uno, así ninguno trabaja sobre una foto vieja de la restauración pendiente;
 * - **misión activa**: One Stop y Three Stop toman un [MissionLease] al abrir y lo sueltan al cerrar. Mientras haya alguno,
 *   la restauración no escribe nada ([RestoreOutcome.MISSION_ACTIVE]). Cada pantalla suelta solo el suyo: si Android
 *   crea la pantalla nueva antes de destruir la vieja, el cierre de la vieja no deja sin proteger a la nueva.
 */
class RestoreCoordinator {
    private val mutex = Mutex()
    private val leases = HashSet<MissionLease>()

    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock { block() }

    /** Lo llama la pantalla de misión en onCreate, antes de cambiar nada en el dron. */
    fun acquireMission(): MissionLease = MissionLease(this).also { synchronized(leases) { leases += it } }

    val missionActive: Boolean get() = synchronized(leases) { leases.isNotEmpty() }

    internal fun release(lease: MissionLease) {
        synchronized(leases) { leases -= lease }
    }
}

/** Una pantalla de misión abierta. [release] es idempotente y solo suelta esta. */
class MissionLease internal constructor(private val owner: RestoreCoordinator) {
    fun release() = owner.release(this)
}

/**
 * Llamada al dron acotada a [timeoutMs]: null si no responde o si falla. Una cancelación de quien llama se propaga
 * (no se confunde con «sin dron»).
 */
internal suspend fun <T> droneCall(timeoutMs: Long, block: suspend () -> T?): T? = try {
    withTimeoutOrNull(timeoutMs) { block() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}
