package mx.com.nexusio.fly.drone.settings

import dji.sdk.keyvalue.key.DJIKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.value.flightcontroller.FailsafeAction
import dji.sdk.keyvalue.value.flightcontroller.GoHomePathMode
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import dji.v5.manager.aircraft.perception.PerceptionManager
import dji.v5.manager.aircraft.perception.data.ObstacleAvoidanceType
import dji.v5.manager.aircraft.perception.data.PerceptionDirection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** [DroneRestorePort] sobre las mismas claves y llamadas de `PerceptionManager` que usan los puertos de misión. */
class DjiDroneRestorePort : DroneRestorePort {
    private val pm get() = PerceptionManager.getInstance()

    class DjiRestoreException(error: IDJIError) : Exception(error.description())

    override suspend fun aircraftSerial(): String? = read(KeyTools.createKey(FlightControllerKey.KeySerialNumber))

    override suspend fun isFlying(): Boolean? = read(KeyTools.createKey(FlightControllerKey.KeyIsFlying))

    override suspend fun write(settingId: String, value: SavedValue) {
        when (settingId) {
            SettingIds.FAILSAFE ->
                set(KeyTools.createKey(FlightControllerKey.KeyFailsafeAction), FailsafeAction.valueOf(enumName(value)))
            SettingIds.RTH_HEIGHT -> set(KeyTools.createKey(FlightControllerKey.KeyGoHomeHeight), int(value))
            SettingIds.RTH_PATH ->
                set(KeyTools.createKey(FlightControllerKey.KeyGoHomePathMode), GoHomePathMode.valueOf(enumName(value)))
            SettingIds.HEIGHT_LIMIT -> set(KeyTools.createKey(FlightControllerKey.KeyHeightLimit), int(value))
            SettingIds.DISTANCE_LIMIT -> set(KeyTools.createKey(FlightControllerKey.KeyDistanceLimit), int(value))
            SettingIds.DISTANCE_LIMIT_ENABLED ->
                set(KeyTools.createKey(FlightControllerKey.KeyDistanceLimitEnabled), bool(value))
            SettingIds.AVOID_TYPE ->
                completion { pm.setObstacleAvoidanceType(ObstacleAvoidanceType.valueOf(enumName(value)), it) }
            else -> writeAvoidance(settingId, value)
        }
    }

    private suspend fun writeAvoidance(settingId: String, value: SavedValue) {
        val parts = settingId.split(".")
        require(parts.size == 3 && parts[0] == "avoid") { "ajuste desconocido: $settingId" }
        val dir = when (parts[1]) {
            "up" -> PerceptionDirection.UPWARD
            "down" -> PerceptionDirection.DOWNWARD
            "horizontal" -> PerceptionDirection.HORIZONTAL
            else -> throw IllegalArgumentException("ajuste desconocido: $settingId")
        }
        when (parts[2]) {
            "enabled" -> completion { pm.setObstacleAvoidanceEnabled(bool(value), dir, it) }
            "braking" -> completion { pm.setObstacleAvoidanceBrakingDistance(dbl(value), dir, it) }
            "warning" -> completion { pm.setObstacleAvoidanceWarningDistance(dbl(value), dir, it) }
            else -> throw IllegalArgumentException("ajuste desconocido: $settingId")
        }
    }

    private fun int(v: SavedValue) = (v as? SavedValue.IntV)?.v ?: throw IllegalArgumentException("se esperaba un entero")
    private fun dbl(v: SavedValue) = (v as? SavedValue.DoubleV)?.v ?: throw IllegalArgumentException("se esperaba un decimal")
    private fun bool(v: SavedValue) = (v as? SavedValue.BoolV)?.v ?: throw IllegalArgumentException("se esperaba un booleano")
    private fun enumName(v: SavedValue) = (v as? SavedValue.EnumV)?.name ?: throw IllegalArgumentException("se esperaba un enum")

    private suspend fun <T> read(key: DJIKey<T>): T? = suspendCancellableCoroutine { cont ->
        KeyManager.getInstance().getValue(key, object : CommonCallbacks.CompletionCallbackWithParam<T> {
            override fun onSuccess(t: T) { if (cont.isActive) cont.resume(t) }
            override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resume(null) }
        })
    }

    private suspend fun <T> set(key: DJIKey<T>, value: T) = completion { cb -> KeyManager.getInstance().setValue(key, value, cb) }

    private suspend fun completion(call: (CommonCallbacks.CompletionCallback) -> Unit) =
        suspendCancellableCoroutine<Unit> { cont ->
            call(object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
                override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resumeWithException(DjiRestoreException(error)) }
            })
        }
}
