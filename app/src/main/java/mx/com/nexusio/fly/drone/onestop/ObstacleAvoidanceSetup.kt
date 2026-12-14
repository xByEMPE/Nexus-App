package mx.com.nexusio.fly.drone.onestop

import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.aircraft.perception.PerceptionManager
import dji.v5.manager.aircraft.perception.data.ObstacleAvoidanceType
import dji.v5.manager.aircraft.perception.data.PerceptionDirection
import dji.v5.manager.KeyManager
import mx.com.nexusio.fly.drone.settings.PendingDroneRestore
import mx.com.nexusio.fly.drone.settings.SavedValue
import mx.com.nexusio.fly.drone.settings.SettingIds
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

enum class AvoidanceDirection { UPWARD, DOWNWARD, HORIZONTAL }

/** Lo que hace falta del SDK para configurar la evasión de obstáculos (interfaz para poder probarlo sin dron). */
interface ObstacleAvoidancePort {
    suspend fun setBrakeMode()
    suspend fun setEnabled(direction: AvoidanceDirection, enabled: Boolean)
    suspend fun setBrakingDistance(direction: AvoidanceDirection, meters: Double)
    suspend fun setWarningDistance(direction: AvoidanceDirection, meters: Double)
}

/**
 * Activa la evasión de obstáculos del propio dron en modo FRENO, como `enableObstacleAvoidanceBrakingWithDefaultValues`
 * del original: es el dron, no la app, quien frena si algo queda a menos de la distancia de frenado, también durante
 * la misión de waypoints. Sin esto el dron vuela con lo que el piloto haya dejado en DJI Pilot (incluso desactivado).
 */
object ObstacleAvoidanceSetup {
    data class DirectionSetting(val direction: AvoidanceDirection, val brakingM: Double, val warningM: Double)

    /** Valores del original: frena a 3 m en todas las direcciones; avisa a 16 m en horizontal y a 10 m arriba/abajo. */
    val DEFAULTS = listOf(
        DirectionSetting(AvoidanceDirection.UPWARD, brakingM = 3.0, warningM = 10.0),
        DirectionSetting(AvoidanceDirection.DOWNWARD, brakingM = 3.0, warningM = 10.0),
        DirectionSetting(AvoidanceDirection.HORIZONTAL, brakingM = 3.0, warningM = 16.0),
    )

    /** Un paso que el dron rechazó, con el motivo. */
    data class Failure(val step: String, val message: String)

    /**
     * Aplica primero el modo FRENO y luego, por dirección, activar + distancia de frenado + distancia de aviso.
     * Si un paso falla se sigue con los demás (mejor proteger lo que se pueda) y se devuelven los fallos.
     */
    suspend fun apply(port: ObstacleAvoidancePort, settings: List<DirectionSetting> = DEFAULTS): List<Failure> {
        val failures = ArrayList<Failure>()
        suspend fun step(name: String, action: suspend () -> Unit) {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += Failure(name, e.message ?: e.javaClass.simpleName)
            }
        }
        step("BRAKE") { port.setBrakeMode() }
        for (s in settings) {
            step("${s.direction} enabled") { port.setEnabled(s.direction, true) }
            step("${s.direction} braking ${s.brakingM} m") { port.setBrakingDistance(s.direction, s.brakingM) }
            step("${s.direction} warning ${s.warningM} m") { port.setWarningDistance(s.direction, s.warningM) }
        }
        return failures
    }
}

/**
 * [ObstacleAvoidancePort] sobre `PerceptionManager` de DJI MSDK v5. Antes de cambiar cada ajuste graba su valor previo
 * en [store] (restauración pendiente, que se aplica con el dron en tierra).
 */
class DjiObstacleAvoidancePort(private val store: PendingDroneRestore) : ObstacleAvoidancePort {
    private val pm get() = PerceptionManager.getInstance()
    private var serial: String? = null

    class DjiAvoidanceException(error: IDJIError) : Exception(error.description())

    private fun AvoidanceDirection.toDji() = when (this) {
        AvoidanceDirection.UPWARD -> PerceptionDirection.UPWARD
        AvoidanceDirection.DOWNWARD -> PerceptionDirection.DOWNWARD
        AvoidanceDirection.HORIZONTAL -> PerceptionDirection.HORIZONTAL
    }

    private fun AvoidanceDirection.settingDir() = when (this) {
        AvoidanceDirection.UPWARD -> "up"
        AvoidanceDirection.DOWNWARD -> "down"
        AvoidanceDirection.HORIZONTAL -> "horizontal"
    }

    override suspend fun setBrakeMode() {
        record(SettingIds.AVOID_TYPE, param<ObstacleAvoidanceType> { pm.getObstacleAvoidanceType(it) }) { SavedValue.EnumV(it.name) }
        completion { pm.setObstacleAvoidanceType(ObstacleAvoidanceType.BRAKE, it) }
    }

    override suspend fun setEnabled(direction: AvoidanceDirection, enabled: Boolean) {
        record(
            SettingIds.avoidEnabled(direction.settingDir()),
            param<Boolean> { pm.getObstacleAvoidanceEnabled(direction.toDji(), it) },
        ) { SavedValue.BoolV(it) }
        completion { pm.setObstacleAvoidanceEnabled(enabled, direction.toDji(), it) }
    }

    override suspend fun setBrakingDistance(direction: AvoidanceDirection, meters: Double) {
        record(
            SettingIds.avoidBraking(direction.settingDir()),
            param<Double> { pm.getObstacleAvoidanceBrakingDistance(direction.toDji(), it) },
        ) { SavedValue.DoubleV(it) }
        completion { pm.setObstacleAvoidanceBrakingDistance(meters, direction.toDji(), it) }
    }

    override suspend fun setWarningDistance(direction: AvoidanceDirection, meters: Double) {
        record(
            SettingIds.avoidWarning(direction.settingDir()),
            param<Double> { pm.getObstacleAvoidanceWarningDistance(direction.toDji(), it) },
        ) { SavedValue.DoubleV(it) }
        completion { pm.setObstacleAvoidanceWarningDistance(meters, direction.toDji(), it) }
    }

    /** Graba el valor previo si se pudo leer (si no, la escritura sigue sin restauración para ese ajuste). */
    private suspend fun <T : Any> record(id: String, previous: T?, toSaved: (T) -> SavedValue) {
        if (previous == null) return
        store.recordIfFirst(aircraftSerial(), id, toSaved(previous))
    }

    private suspend fun aircraftSerial(): String = serial ?: (readSerial() ?: "").also { serial = it }

    private suspend fun readSerial(): String? = suspendCancellableCoroutine { cont ->
        KeyManager.getInstance().getValue(
            KeyTools.createKey(FlightControllerKey.KeySerialNumber),
            object : CommonCallbacks.CompletionCallbackWithParam<String> {
                override fun onSuccess(t: String?) { if (cont.isActive) cont.resume(t) }
                override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resume(null) }
            },
        )
    }

    /** Lee un valor del dron; null si no responde (entonces ese ajuste no se podrá restaurar). */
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
                override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resumeWithException(DjiAvoidanceException(error)) }
            })
        }
}
