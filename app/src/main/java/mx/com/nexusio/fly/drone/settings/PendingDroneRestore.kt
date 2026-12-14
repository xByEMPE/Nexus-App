package mx.com.nexusio.fly.drone.settings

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

data class Pending(val aircraftSerial: String, val entries: List<Pair<String, SavedValue>>)

class PendingDroneRestore(private val storage: RestoreStorage) {

    fun recordIfFirst(aircraftSerial: String, settingId: String, previous: SavedValue) {
        val current = read()
        if (current != null && current.aircraftSerial != aircraftSerial) return
        val entries = current?.entries.orEmpty()
        if (entries.any { it.first == settingId }) return
        write(Pending(aircraftSerial, entries + (settingId to previous)))
    }

    fun pending(): Pending? = read()

    fun remove(settingIds: Collection<String>) {
        val current = read() ?: return
        val left = current.entries.filter { it.first !in settingIds }
        write(if (left.isEmpty()) null else current.copy(entries = left))
    }

    fun isEmpty(): Boolean = read() == null

    private fun read(): Pending? = try {
        val raw = storage.load()
        if (raw.isNullOrBlank()) null else {
            val o = JSONObject(raw)
            val arr = o.getJSONArray("entries")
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
            if (entries.isEmpty()) null else Pending(o.getString("serial"), entries)
        }
    } catch (_: Exception) {
        null
    }

    private fun write(p: Pending?) {
        if (p == null) {
            storage.save("")
            return
        }
        val arr = JSONArray()
        for ((id, v) in p.entries) {
            val e = JSONObject().put("id", id)
            when (v) {
                is SavedValue.IntV -> e.put("t", "i").put("v", v.v)
                is SavedValue.DoubleV -> e.put("t", "d").put("v", v.v)
                is SavedValue.BoolV -> e.put("t", "b").put("v", v.v)
                is SavedValue.EnumV -> e.put("t", "e").put("v", v.name)
            }
            arr.put(e)
        }
        storage.save(JSONObject().put("serial", p.aircraftSerial).put("entries", arr).toString())
    }
}

interface DroneRestorePort {
    suspend fun aircraftSerial(): String?
    suspend fun isFlying(): Boolean?
    suspend fun write(settingId: String, value: SavedValue)
}

enum class RestoreOutcome { NOTHING, APPLIED, PARTIAL, IN_FLIGHT, OTHER_AIRCRAFT, NO_DRONE }

class DroneRestorer(private val store: PendingDroneRestore, private val port: DroneRestorePort) {

    private val lastIds = setOf(
        SettingIds.HEIGHT_LIMIT, SettingIds.DISTANCE_LIMIT, SettingIds.DISTANCE_LIMIT_ENABLED
    )

    suspend fun restoreIfLanded(): RestoreOutcome {
        val pending = store.pending() ?: return RestoreOutcome.NOTHING
        val flying = try { port.isFlying() } catch (_: Exception) { null }
            ?: return RestoreOutcome.NO_DRONE
        if (flying) return RestoreOutcome.IN_FLIGHT
        val serial = try { port.aircraftSerial() } catch (_: Exception) { null }
            ?: return RestoreOutcome.NO_DRONE
        if (serial != pending.aircraftSerial) return RestoreOutcome.OTHER_AIRCRAFT

        // Orden inverso; los límites al final (DJI rechaza una altura máxima menor que la RTH actual).
        val reversed = pending.entries.reversed()
        val ordered = reversed.filter { it.first !in lastIds } + reversed.filter { it.first in lastIds }
        val done = mutableListOf<String>()
        var failed = false
        for ((id, value) in ordered) {
            try {
                port.write(id, value)
                done += id
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        store.remove(done)
        return if (failed) RestoreOutcome.PARTIAL else RestoreOutcome.APPLIED
    }
}
