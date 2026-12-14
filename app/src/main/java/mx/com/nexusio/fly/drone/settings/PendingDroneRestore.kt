package mx.com.nexusio.fly.drone.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

sealed interface SavedValue {
    data class IntV(val v: Int) : SavedValue
    data class DoubleV(val v: Double) : SavedValue
    data class BoolV(val v: Boolean) : SavedValue
    data class EnumV(val name: String) : SavedValue
}

interface RestoreStorage {
    fun load(): String?
    fun save(json: String)
}

object SettingIds {
    const val FAILSAFE = "failsafe"
    const val RTH_HEIGHT = "rth.height"
    const val RTH_PATH = "rth.path"
    const val HEIGHT_LIMIT = "limit.height"
    const val DISTANCE_LIMIT = "limit.distance"
    const val DISTANCE_LIMIT_ENABLED = "limit.distance.enabled"
    const val AVOID_TYPE = "avoid.type"

    /** [dir]: "up" | "down" | "horizontal". */
    fun avoidEnabled(dir: String) = "avoid.$dir.enabled"
    fun avoidBraking(dir: String) = "avoid.$dir.braking"
    fun avoidWarning(dir: String) = "avoid.$dir.warning"
}

/** Lo pendiente de un dron: valores previos en el orden en que se grabaron. */
data class Pending(val aircraftSerial: String, val entries: List<Pair<String, SavedValue>>)

/**
 * Restauración pendiente guardada en el teléfono, separada por dron (serial). Formato:
 * `{"aircraft":{"<serial>":[{"id":…,"t":…,"v":…},…]}}`. Un archivo dañado o del formato anterior (un solo dron) se
 * lee como vacío. Cada operación es atómica (leer → modificar → guardar bajo el monitor del objeto).
 */
class PendingDroneRestore(private val storage: RestoreStorage) {

    /** Graba el valor previo de [settingId] para [aircraftSerial], salvo que ese dron ya lo tenga pendiente. */
    @Synchronized
    fun recordIfFirst(aircraftSerial: String, settingId: String, previous: SavedValue) {
        val all = read()
        val entries = all[aircraftSerial].orEmpty()
        if (entries.any { it.first == settingId }) return
        all[aircraftSerial] = entries + (settingId to previous)
        write(all)
    }

    /** Lo pendiente del dron [aircraftSerial]; null si no tiene nada. */
    @Synchronized
    fun pending(aircraftSerial: String): Pending? = read()[aircraftSerial]?.let { Pending(aircraftSerial, it) }

    /** [settingId] está pendiente para el dron [aircraftSerial]. */
    @Synchronized
    fun has(aircraftSerial: String, settingId: String): Boolean =
        read()[aircraftSerial]?.any { it.first == settingId } == true

    @Synchronized
    fun remove(aircraftSerial: String, settingIds: Collection<String>) {
        if (settingIds.isEmpty()) return
        val all = read()
        val entries = all[aircraftSerial] ?: return
        val left = entries.filter { it.first !in settingIds }
        if (left.size == entries.size) return
        if (left.isEmpty()) all.remove(aircraftSerial) else all[aircraftSerial] = left
        write(all)
    }

    /** Ningún dron tiene nada pendiente. */
    @Synchronized
    fun isEmpty(): Boolean = read().isEmpty()

    private fun read(): LinkedHashMap<String, List<Pair<String, SavedValue>>> {
        val out = LinkedHashMap<String, List<Pair<String, SavedValue>>>()
        try {
            val raw = storage.load()
            if (raw.isNullOrBlank()) return out
            val aircraft = JSONObject(raw).optJSONObject("aircraft") ?: return out
            for (serial in aircraft.keys()) {
                val arr = aircraft.getJSONArray(serial)
                val entries = (0 until arr.length()).map { i ->
                    val e = arr.getJSONObject(i)
                    e.getString("id") to when (e.getString("t")) {
                        "i" -> SavedValue.IntV(e.getInt("v"))
                        "d" -> SavedValue.DoubleV(e.getDouble("v"))
                        "b" -> SavedValue.BoolV(e.getBoolean("v"))
                        "e" -> SavedValue.EnumV(e.getString("v"))
                        else -> throw IllegalArgumentException("tipo")
                    }
                }
                if (serial.isNotEmpty() && entries.isNotEmpty()) out[serial] = entries
            }
        } catch (_: Exception) {
            out.clear()
        }
        return out
    }

    private fun write(all: Map<String, List<Pair<String, SavedValue>>>) {
        val aircraft = JSONObject()
        for ((serial, entries) in all) {
            if (entries.isEmpty()) continue
            val arr = JSONArray()
            for ((id, v) in entries) {
                val e = JSONObject().put("id", id)
                when (v) {
                    is SavedValue.IntV -> e.put("t", "i").put("v", v.v)
                    is SavedValue.DoubleV -> e.put("t", "d").put("v", v.v)
                    is SavedValue.BoolV -> e.put("t", "b").put("v", v.v)
                    is SavedValue.EnumV -> e.put("t", "e").put("v", v.name)
                }
                arr.put(e)
            }
            aircraft.put(serial, arr)
        }
        storage.save(if (aircraft.length() == 0) "" else JSONObject().put("aircraft", aircraft).toString())
    }
}

interface DroneRestorePort {
    suspend fun aircraftSerial(): String?
    suspend fun isFlying(): Boolean?
    suspend fun write(settingId: String, value: SavedValue)
}

/** Resultado de [DroneRestorer.manualChange]: lo que devolvió el cambio y si el dron conectado aún tiene algo pendiente. */
data class ManualChange<T>(val result: T, val pendingLeft: Boolean)

enum class RestoreOutcome { NOTHING, APPLIED, PARTIAL, IN_FLIGHT, OTHER_AIRCRAFT, NO_DRONE, MISSION_ACTIVE }

/**
 * Aplica la restauración pendiente con el dron en tierra. Corre bajo el cerrojo de [coordinator] y sin cancelación:
 * una vez empezada termina (cada llamada al dron va acotada a [timeoutMs]) y siempre quita de lo pendiente lo que sí
 * escribió.
 */
class DroneRestorer(
    private val store: PendingDroneRestore,
    private val port: DroneRestorePort,
    private val coordinator: RestoreCoordinator,
    private val timeoutMs: Long = DRONE_TIMEOUT_MS,
) {

    private val lastIds = setOf(
        SettingIds.HEIGHT_LIMIT, SettingIds.DISTANCE_LIMIT, SettingIds.DISTANCE_LIMIT_ENABLED
    )

    suspend fun restoreIfLanded(): RestoreOutcome = withContext(NonCancellable) {
        coordinator.withLock { restoreLocked() }
    }

    /**
     * Un cambio del piloto en Ajustes, bajo el mismo cerrojo que la restauración: hace [change] y, si [succeeded], quita
     * [ids] de lo pendiente del dron conectado (si no, la restauración pisaría al aterrizar el valor recién elegido).
     * Sin serial legible no se quita nada. Corre sin cancelación, como la escritura de Ajustes.
     */
    suspend fun <T> manualChange(
        ids: Collection<String>,
        change: suspend () -> T,
        succeeded: (T) -> Boolean,
    ): ManualChange<T> = withContext(NonCancellable) {
        coordinator.withLock {
            val result = change()
            val serial = if (store.isEmpty()) null else droneCall(timeoutMs) { port.aircraftSerial() }?.takeIf { it.isNotEmpty() }
            if (serial != null && succeeded(result)) store.remove(serial, ids)
            val left = if (serial != null) store.pending(serial) != null else !store.isEmpty()
            ManualChange(result, left)
        }
    }

    private suspend fun restoreLocked(): RestoreOutcome {
        if (store.isEmpty()) return RestoreOutcome.NOTHING
        // Una pantalla de misión abierta manda: lo que fijó no se deshace hasta que se cierre.
        if (coordinator.missionActive) return RestoreOutcome.MISSION_ACTIVE
        val flying = droneCall(timeoutMs) { port.isFlying() } ?: return RestoreOutcome.NO_DRONE
        val serial = droneCall(timeoutMs) { port.aircraftSerial() }?.takeIf { it.isNotEmpty() }
            ?: return RestoreOutcome.NO_DRONE
        // Solo lo del dron conectado; lo de otros drones espera a que se conecten.
        val pending = store.pending(serial) ?: return RestoreOutcome.OTHER_AIRCRAFT
        if (flying) return RestoreOutcome.IN_FLIGHT

        // Orden inverso; los límites al final (DJI rechaza una altura máxima menor que la RTH actual).
        val reversed = pending.entries.reversed()
        val ordered = reversed.filter { it.first !in lastIds } + reversed.filter { it.first in lastIds }
        val done = mutableListOf<String>()
        var failed = false
        var interrupted = false
        try {
            for ((id, value) in ordered) {
                // Si se abrió una misión a mitad (p. ej. otro One Stop), ya está fijando sus ajustes: no se escribe
                // nada más encima. Lo que falta queda pendiente y se restaurará al cerrar esa misión.
                if (coordinator.missionActive) {
                    interrupted = true
                    break
                }
                if (write(id, value)) done += id else failed = true
            }
        } finally {
            store.remove(serial, done)
        }
        return when {
            interrupted -> RestoreOutcome.MISSION_ACTIVE
            failed -> RestoreOutcome.PARTIAL
            else -> RestoreOutcome.APPLIED
        }
    }

    /** true si el dron confirmó la escritura; false si la rechazó o no respondió a tiempo (queda pendiente). */
    private suspend fun write(id: String, value: SavedValue): Boolean = try {
        withTimeoutOrNull(timeoutMs) { port.write(id, value); true } ?: false
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}
