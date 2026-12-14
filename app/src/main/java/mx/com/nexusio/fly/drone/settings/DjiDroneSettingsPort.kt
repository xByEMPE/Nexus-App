package mx.com.nexusio.fly.drone.settings

import dji.sdk.keyvalue.key.DJIKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.key.RemoteControllerKey
import dji.sdk.keyvalue.value.common.EmptyMsg
import dji.sdk.keyvalue.value.common.LocationCoordinate2D
import dji.sdk.keyvalue.value.flightcontroller.FailsafeAction
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import dji.v5.manager.aircraft.perception.PerceptionManager
import dji.v5.manager.aircraft.perception.data.ObstacleAvoidanceType
import dji.v5.manager.aircraft.perception.data.PerceptionDirection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import mx.com.nexusio.fly.drone.onestop.AvoidanceDirection

/**
 * [DroneSettingsPort] sobre `KeyManager` y `PerceptionManager`. Solo lee y escribe lo que pide el piloto: no graba
 * restauraciones (eso es de las misiones). Una lectura que falla devuelve null (no disponible).
 */
class DjiDroneSettingsPort : DroneSettingsPort {
    private val pm get() = PerceptionManager.getInstance()

    class DjiSettingsException(error: IDJIError) :
        Exception(error.description().ifBlank { "Error del dron (${error.errorCode()})" })

    private enum class Dir(val dji: PerceptionDirection) {
        H(PerceptionDirection.HORIZONTAL), UP(PerceptionDirection.UPWARD), DOWN(PerceptionDirection.DOWNWARD)
    }

    private fun avoidDir(f: Field): Dir? = when (f) {
        Field.AVOID_H_BRAKE, Field.AVOID_H_WARN -> Dir.H
        Field.AVOID_UP_BRAKE, Field.AVOID_UP_WARN -> Dir.UP
        Field.AVOID_DOWN_BRAKE, Field.AVOID_DOWN_WARN -> Dir.DOWN
        else -> null
    }

    private fun isBrake(f: Field) = f == Field.AVOID_H_BRAKE || f == Field.AVOID_UP_BRAKE || f == Field.AVOID_DOWN_BRAKE

    override suspend fun read(field: Field): Any? = when (field) {
        Field.HEIGHT_LIMIT -> readKey(KeyTools.createKey(FlightControllerKey.KeyHeightLimit))
        Field.DISTANCE_LIMIT_ENABLED -> readKey(KeyTools.createKey(FlightControllerKey.KeyDistanceLimitEnabled))
        Field.DISTANCE_LIMIT -> readKey(KeyTools.createKey(FlightControllerKey.KeyDistanceLimit))
        Field.RTH_HEIGHT -> readKey(KeyTools.createKey(FlightControllerKey.KeyGoHomeHeight))
        Field.FAILSAFE -> readKey(KeyTools.createKey(FlightControllerKey.KeyFailsafeAction))?.name?.takeIf { it != "UNKNOWN" }
        Field.BATTERY_LOW -> readKey(KeyTools.createKey(FlightControllerKey.KeyLowBatteryWarningThreshold))
        Field.BATTERY_SERIOUS -> readKey(KeyTools.createKey(FlightControllerKey.KeySeriousLowBatteryWarningThreshold))
        Field.AVOID_TYPE -> param<ObstacleAvoidanceType> { pm.getObstacleAvoidanceType(it) }?.name?.takeIf { it != "UNKNOWN" }
        else -> {
            val d = avoidDir(field)!!
            if (isBrake(field)) param<Double> { pm.getObstacleAvoidanceBrakingDistance(d.dji, it) }
            else param<Double> { pm.getObstacleAvoidanceWarningDistance(d.dji, it) }
        }
    }

    override suspend fun write(field: Field, value: Any) {
        when (field) {
            Field.HEIGHT_LIMIT -> writeKey(KeyTools.createKey(FlightControllerKey.KeyHeightLimit), value as Int)
            Field.DISTANCE_LIMIT_ENABLED -> writeKey(KeyTools.createKey(FlightControllerKey.KeyDistanceLimitEnabled), value as Boolean)
            Field.DISTANCE_LIMIT -> writeKey(KeyTools.createKey(FlightControllerKey.KeyDistanceLimit), value as Int)
            Field.RTH_HEIGHT -> writeKey(KeyTools.createKey(FlightControllerKey.KeyGoHomeHeight), value as Int)
            Field.FAILSAFE -> writeKey(KeyTools.createKey(FlightControllerKey.KeyFailsafeAction), FailsafeAction.valueOf(value as String))
            Field.BATTERY_LOW -> writeKey(KeyTools.createKey(FlightControllerKey.KeyLowBatteryWarningThreshold), value as Int)
            Field.BATTERY_SERIOUS -> writeKey(KeyTools.createKey(FlightControllerKey.KeySeriousLowBatteryWarningThreshold), value as Int)
            Field.AVOID_TYPE -> completion { pm.setObstacleAvoidanceType(ObstacleAvoidanceType.valueOf(value as String), it) }
            else -> {
                val d = avoidDir(field)!!
                val m = value as Double
                if (isBrake(field)) completion { pm.setObstacleAvoidanceBrakingDistance(m, d.dji, it) }
                else completion { pm.setObstacleAvoidanceWarningDistance(m, d.dji, it) }
            }
        }
    }

    override suspend fun intRange(field: Field): IntRange? = when (field) {
        Field.HEIGHT_LIMIT -> readKey(KeyTools.createKey(FlightControllerKey.KeyHeightLimitRange))?.let { r ->
            val min = r.min
            val max = r.max
            if (min != null && max != null) min..max else null
        }
        Field.DISTANCE_LIMIT -> readKey(KeyTools.createKey(FlightControllerKey.KeyDistanceLimitRange))?.let { r ->
            val min = r.min
            val max = r.max
            if (min != null && max != null) min..max else null
        }
        Field.RTH_HEIGHT -> readKey(KeyTools.createKey(FlightControllerKey.KeyGoHomeHeightRange))?.let { r ->
            val min = r.min
            val max = r.max
            if (min != null && max != null) min..max else null
        }
        // El SDK 5.20.1 no da rango para los umbrales de batería.
        else -> null
    }

    /** El SDK 5.20.1 no expone rangos de las distancias de evasión. */
    override suspend fun doubleRange(field: Field): ClosedFloatingPointRange<Double>? = null

    override suspend fun setAvoidanceEnabled(direction: AvoidanceDirection, enabled: Boolean) {
        val d = when (direction) {
            AvoidanceDirection.UPWARD -> PerceptionDirection.UPWARD
            AvoidanceDirection.DOWNWARD -> PerceptionDirection.DOWNWARD
            AvoidanceDirection.HORIZONTAL -> PerceptionDirection.HORIZONTAL
        }
        completion { pm.setObstacleAvoidanceEnabled(enabled, d, it) }
    }

    override suspend fun setHomeToAircraft() = suspendCancellableCoroutine<Unit> { cont ->
        KeyManager.getInstance().performAction(
            KeyTools.createKey(FlightControllerKey.KeyHomeLocationUsingCurrentAircraftLocation),
            object : CommonCallbacks.CompletionCallbackWithParam<EmptyMsg> {
                override fun onSuccess(t: EmptyMsg?) { if (cont.isActive) cont.resume(Unit) }
                override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resumeWithException(DjiSettingsException(error)) }
            },
        )
    }

    override suspend fun setHomeToController() {
        val info = when (val r = readKeyOrError(KeyTools.createKey(RemoteControllerKey.KeyRcGPSInfo))) {
            is KeyRead.Ok -> r.value
            is KeyRead.Failed -> {
                if (RcGpsRules.isUnsupportedError(r.error.errorCode())) {
                    throw UnsupportedOperationException("El control no tiene GPS")
                }
                // Control desconectado, ocupado o sin respuesta: pasajero.
                throw RcGpsNoFixException()
            }
        }
        val loc = info?.location
        val lat = loc?.latitude
        val lon = loc?.longitude
        if (info == null || lat == null || lon == null || !RcGpsRules.hasFix(info.isValid, lat, lon)) {
            throw RcGpsNoFixException()
        }
        writeKey(KeyTools.createKey(FlightControllerKey.KeyHomeLocation), LocationCoordinate2D(lat, lon))
    }

    private sealed interface KeyRead<out T> {
        class Ok<T>(val value: T?) : KeyRead<T>
        class Failed(val error: IDJIError) : KeyRead<Nothing>
    }

    /** Como [readKey], pero conserva el error de DJI para distinguir «clave no soportada» de un fallo pasajero. */
    private suspend fun <T> readKeyOrError(key: DJIKey<T>): KeyRead<T> = suspendCancellableCoroutine { cont ->
        KeyManager.getInstance().getValue(key, object : CommonCallbacks.CompletionCallbackWithParam<T> {
            override fun onSuccess(t: T) { if (cont.isActive) cont.resume(KeyRead.Ok(t)) }
            override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resume(KeyRead.Failed(error)) }
        })
    }

    private suspend fun <T> readKey(key: DJIKey<T>): T? = suspendCancellableCoroutine { cont ->
        KeyManager.getInstance().getValue(key, object : CommonCallbacks.CompletionCallbackWithParam<T> {
            override fun onSuccess(t: T) { if (cont.isActive) cont.resume(t) }
            override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resume(null) }
        })
    }

    private suspend fun <T> writeKey(key: DJIKey<T>, value: T) = suspendCancellableCoroutine<Unit> { cont ->
        KeyManager.getInstance().setValue(key, value, object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
            override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resumeWithException(DjiSettingsException(error)) }
        })
    }

    private suspend fun <T> param(call: (CommonCallbacks.CompletionCallbackWithParam<T>) -> Unit): T? =
        suspendCancellableCoroutine { cont ->
            call(object : CommonCallbacks.CompletionCallbackWithParam<T> {
                override fun onSuccess(t: T) { if (cont.isActive) cont.resume(t) }
                override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resume(null) }
            })
        }

    private suspend fun completion(call: (CommonCallbacks.CompletionCallback) -> Unit) =
        suspendCancellableCoroutine<Unit> { cont ->
            call(object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
                override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resumeWithException(DjiSettingsException(error)) }
            })
        }
}
