package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Graba el valor previo de un ajuste en [store] y luego lo escribe. Lógica compartida por los puertos DJI de misión:
 * - todo «leer previo → grabar → escribir» corre bajo el cerrojo de [coordinator], así una restauración no lo intercala;
 * - un id cuenta como grabado solo mientras está en [store] para este dron: si una restauración ya lo devolvió (o el
 *   archivo se perdió), el siguiente cambio vuelve a leer y grabar el valor que tiene el dron;
 * - el serial solo se guarda en memoria si no está vacío (una lectura fallida se reintenta en la siguiente escritura);
 * - sin serial conocido no se graba nada (se avisa por [log] y [serialMissed]), pero la escritura se hace igual;
 * - sin valor previo legible, o con un enum "UNKNOWN", no se graba (no se podría restaurar);
 * - cada llamada al dron va acotada a [timeoutMs]; una escritura sin respuesta lanza [DroneTimeoutException];
 * - si el dron rechaza la escritura tras grabar por primera vez, ese id se quita de lo pendiente. Si no respondió o se
 *   canceló, se conserva: la escritura pudo llegar, y restaurar un valor que no cambió no hace daño.
 */
class RestoreRecorder(
    private val store: PendingDroneRestore,
    private val coordinator: RestoreCoordinator,
    private val timeoutMs: Long = DRONE_TIMEOUT_MS,
    private val log: (String) -> Unit = {},
    private val serialSource: suspend () -> String?,
) {
    private var serial: String? = null

    /** Algún cambio no se pudo grabar porque el dron no dio su serial: no se restaurará solo. */
    @Volatile
    var serialMissed = false
        private set

    suspend fun <T : Any> change(
        id: String,
        read: suspend () -> T?,
        write: suspend (T) -> Unit,
        value: T,
        toSaved: (T) -> SavedValue?,
    ) = coordinator.withLock {
        val s = serial ?: droneCall(timeoutMs) { serialSource() }?.takeIf { it.isNotEmpty() }?.also { serial = it }
        var justRecorded = false
        if (s == null) {
            serialMissed = true
            log("Sin serial del dron: «$id» se cambia sin guardar su valor previo (no se restaurará solo)")
        } else if (!store.has(s, id)) {
            val saved = droneCall(timeoutMs) { read() }?.let(toSaved)
            if (saved != null) {
                store.recordIfFirst(s, id, saved)
                justRecorded = store.has(s, id)
            }
        }
        val ok = try {
            withTimeoutOrNull(timeoutMs) { write(value); true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (justRecorded && s != null) store.remove(s, listOf(id))
            throw e
        }
        if (ok == null) throw DroneTimeoutException()
    }

    companion object {
        fun enumSaved(e: Enum<*>): SavedValue? = if (e.name == "UNKNOWN") null else SavedValue.EnumV(e.name)
    }
}
