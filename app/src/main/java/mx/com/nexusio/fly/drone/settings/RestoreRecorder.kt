package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.CancellationException

/**
 * Graba el valor previo de un ajuste en [store] y luego lo escribe. Lógica compartida por los puertos DJI de misión:
 * - el serial solo se guarda en memoria si no está vacío (una lectura fallida se reintenta en la siguiente escritura);
 * - sin serial conocido o sin valor previo legible no se graba nada, pero la escritura se hace igual;
 * - un valor "UNKNOWN" de un enum no se graba (no se podría restaurar);
 * - un id ya grabado por este recorder no vuelve a leer el valor previo;
 * - si la escritura falla tras grabar por primera vez, ese id se quita de la restauración pendiente.
 */
class RestoreRecorder(
    private val store: PendingDroneRestore,
    private val serialSource: suspend () -> String?,
) {
    private var serial: String? = null
    private val recorded = mutableSetOf<String>()

    suspend fun <T : Any> change(
        id: String,
        read: suspend () -> T?,
        write: suspend (T) -> Unit,
        value: T,
        toSaved: (T) -> SavedValue?,
    ) {
        var justRecorded = false
        if (id !in recorded) {
            val saved = read()?.let(toSaved)
            val s = serial ?: serialSource()?.takeIf { it.isNotEmpty() }?.also { serial = it }
            if (saved != null && s != null) {
                val wasPending = store.pending()?.entries?.any { it.first == id } == true
                store.recordIfFirst(s, id, saved)
                val p = store.pending()
                if (p != null && p.aircraftSerial == s && p.entries.any { it.first == id }) {
                    recorded += id
                    justRecorded = !wasPending
                }
            }
        }
        try {
            write(value)
        } catch (e: Exception) {
            if (justRecorded) {
                store.remove(listOf(id))
                recorded -= id
            }
            throw e
        }
    }

    companion object {
        fun enumSaved(e: Enum<*>): SavedValue? = if (e.name == "UNKNOWN") null else SavedValue.EnumV(e.name)
    }
}
