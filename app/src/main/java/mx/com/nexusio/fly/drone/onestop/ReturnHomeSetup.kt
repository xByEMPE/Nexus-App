package mx.com.nexusio.fly.drone.onestop

import mx.com.nexusio.fly.drone.onestop.flightcore.ReturnHomeSafety
import mx.com.nexusio.fly.drone.settings.DroneRestoreProvider
import mx.com.nexusio.fly.drone.settings.PendingDroneRestore
import mx.com.nexusio.fly.drone.settings.RestoreCoordinator
import mx.com.nexusio.fly.drone.settings.RestoreRecorder
import mx.com.nexusio.fly.drone.settings.SavedValue
import mx.com.nexusio.fly.drone.settings.SettingIds
import dji.sdk.keyvalue.key.DJIKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.value.common.EmptyMsg
import dji.sdk.keyvalue.value.flightcontroller.FailsafeAction
import dji.sdk.keyvalue.value.flightcontroller.GoHomePathMode
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import android.util.Log
import dji.v5.manager.KeyManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Lo que hace falta del SDK para la vuelta a casa (interfaz para poder probarlo sin dron). */
interface ReturnHomePort {
    /** Punto de despegue (latitud, longitud), o null si el dron no lo tiene. */
    suspend fun homeLocation(): Pair<Double, Double>?

    /** Alturas de RTH que acepta el dron (rango de la clave y límite de altura), o null si no responde. */
    suspend fun rthHeightRange(): IntRange?

    /** Ante pérdida de enlace en vuelo manual: volver a casa. */
    suspend fun setFailsafeGoHome() = setFailsafe("GOHOME")

    /** [action]: "GOHOME" | "HOVER" | "LANDING". */
    suspend fun setFailsafe(action: String) {
        throw UnsupportedOperationException("failsafe not supported")
    }

    suspend fun heightLimit(): Int? {
        throw UnsupportedOperationException("height limit not supported")
    }

    suspend fun heightLimitRange(): IntRange? {
        throw UnsupportedOperationException("height limit range not supported")
    }

    suspend fun setHeightLimit(m: Int) {
        throw UnsupportedOperationException("height limit not supported")
    }

    /**
     * (activado, metros) del límite de distancia. null solo si no se puede leer si está activado; los metros son null si
     * no se pueden leer (con el límite desactivado no hacen falta).
     */
    suspend fun distanceLimit(): Pair<Boolean, Int?>? {
        throw UnsupportedOperationException("distance limit not supported")
    }

    suspend fun distanceLimitRange(): IntRange? {
        throw UnsupportedOperationException("distance limit range not supported")
    }

    /** Solo escribe el valor; nunca activa ni desactiva el límite. */
    suspend fun setDistanceLimit(m: Int) {
        throw UnsupportedOperationException("distance limit not supported")
    }

    /** RTH a altura fija (sube, recta y baja), la que modela [ReturnHomeSafety]; no todos los drones la tienen. */
    suspend fun setFixedHeightPath()

    suspend fun setRthHeight(meters: Int)

    /**
     * Pone el punto de casa en la posición actual del dron (botón H). No se restaura al salir: es un lugar, no un ajuste.
     * La altitud de referencia no cambia (sigue siendo la del despegue), así que las medidas siguen valiendo.
     */
    suspend fun setHomeToAircraftLocation() {
        throw UnsupportedOperationException("set home not supported")
    }
}

/**
 * Vuelta a casa del One Stop. La app auditada deja la RTH a 20 m y, ante pérdida de enlace, el dron se queda junto a
 * la pala hasta la batería baja; desde detrás del rotor eso acaba en contacto (simulación). Aquí, al abrir el One Stop:
 * ante pérdida de enlace se vuelve a casa (en la misión lo fija el KMZ con `goBack`), por la ruta de altura fija, y la
 * altura de RTH la va cambiando [ReturnHomeHeightController] según el tramo de la misión.
 */
object ReturnHomeSetup {
    /** Un paso que el dron rechazó, con el motivo; los opcionales no los tienen todos los drones. */
    data class Failure(val step: String, val message: String, val optional: Boolean = false)

    /** Antes de medir el dron va delante del rotor: vuelve a la altura a la que esté ([ReturnHomeSafety.Profile.LEVEL]). */
    suspend fun prepare(port: ReturnHomePort, levelHeightM: Int = ReturnHomeSafety.DJI_MIN_RTH_HEIGHT_M): List<Failure> {
        val failures = ArrayList<Failure>()
        suspend fun step(name: String, optional: Boolean = false, action: suspend () -> Unit) {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += Failure(name, e.message ?: e.javaClass.simpleName, optional)
            }
        }
        step("RC lost → RTH") { port.setFailsafeGoHome() }
        step("RTH fixed height", optional = true) { port.setFixedHeightPath() }
        step("RTH height $levelHeightM m") { port.setRthHeight(levelHeightM) }
        return failures
    }

    /** Alturas de los dos perfiles dentro de lo que acepta el dron; [climbClamped] si no llega a pasar por encima del rotor. */
    data class Heights(val heights: ReturnHomeSafety.Heights, val climbClamped: Boolean)

    fun heightsWithin(range: IntRange?, climbNeededM: Int): Heights {
        val level = range?.let { ReturnHomeSafety.DJI_MIN_RTH_HEIGHT_M.coerceIn(it.first, it.last) } ?: ReturnHomeSafety.DJI_MIN_RTH_HEIGHT_M
        val climb = range?.let { climbNeededM.coerceAtMost(it.last) } ?: climbNeededM
        return Heights(ReturnHomeSafety.Heights(level, climb), climb < climbNeededM)
    }
}

/**
 * Cambia la altura de RTH del dron según el waypoint que tiene más cerca, siguiendo el programa de
 * [ReturnHomeSafety.schedule]. Solo escribe cuando cambia (dos veces por misión en las simulaciones); si el dron
 * rechaza el cambio, lo reintenta en la siguiente llamada.
 */
class ReturnHomeHeightController(private val port: ReturnHomePort) {
    var schedule: ReturnHomeSafety.Schedule? = null
        set(value) { field = value; applied = null }

    /** Última altura que el dron aceptó (null si aún ninguna con este programa). */
    var applied: Int? = null
        private set
    private var busy = false

    /** Llamar periódicamente con el waypoint más cercano; devuelve la altura escrita si hubo que cambiarla. */
    suspend fun update(index: Int): Int? {
        val wanted = schedule?.heightAt(index) ?: return null
        if (busy || wanted == applied) return null
        busy = true
        return try {
            port.setRthHeight(wanted)
            applied = wanted
            wanted
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            busy = false
        }
    }
}

/** [ReturnHomePort] sobre las claves del controlador de vuelo de DJI MSDK v5, guardando los valores previos en [store]. */
class DjiReturnHomePort(
    private val store: PendingDroneRestore,
    coordinator: RestoreCoordinator = DroneRestoreProvider.coordinator,
) : ReturnHomePort {
    private val recorder = RestoreRecorder(store, coordinator, log = { Log.w("DjiReturnHomePort", it) }) {
        read(KeyTools.createKey(FlightControllerKey.KeySerialNumber))
    }

    class DjiReturnHomeException(error: IDJIError) : Exception(error.description())

    /** Algún cambio no quedó grabado para restaurarlo porque el dron no dio su serial. */
    val restoreUnrecorded: Boolean get() = recorder.serialMissed

    override suspend fun homeLocation(): Pair<Double, Double>? {
        if (read(KeyTools.createKey(FlightControllerKey.KeyIsHomeLocationSet)) != true) return null
        val h = read(KeyTools.createKey(FlightControllerKey.KeyHomeLocation)) ?: return null
        return h.latitude to h.longitude
    }

    override suspend fun rthHeightRange(): IntRange? {
        val r = read(KeyTools.createKey(FlightControllerKey.KeyGoHomeHeightRange)) ?: return null
        val min = r.min ?: return null
        var max = r.max ?: return null
        read(KeyTools.createKey(FlightControllerKey.KeyHeightLimit))?.let { max = minOf(max, it) }
        return min..max
    }

    override suspend fun setFailsafe(action: String) = change(
        SettingIds.FAILSAFE, KeyTools.createKey(FlightControllerKey.KeyFailsafeAction), FailsafeAction.valueOf(action),
    ) { RestoreRecorder.enumSaved(it) }

    override suspend fun setFixedHeightPath() = change(
        SettingIds.RTH_PATH, KeyTools.createKey(FlightControllerKey.KeyGoHomePathMode), GoHomePathMode.HEIGHT_FIXED,
    ) { RestoreRecorder.enumSaved(it) }

    override suspend fun setRthHeight(meters: Int) = change(
        SettingIds.RTH_HEIGHT, KeyTools.createKey(FlightControllerKey.KeyGoHomeHeight), meters,
    ) { SavedValue.IntV(it) }

    override suspend fun heightLimit(): Int? = read(KeyTools.createKey(FlightControllerKey.KeyHeightLimit))

    override suspend fun heightLimitRange(): IntRange? {
        val r = read(KeyTools.createKey(FlightControllerKey.KeyHeightLimitRange)) ?: return null
        val min = r.min ?: return null
        val max = r.max ?: return null
        return min..max
    }

    override suspend fun setHeightLimit(m: Int) = change(
        SettingIds.HEIGHT_LIMIT, KeyTools.createKey(FlightControllerKey.KeyHeightLimit), m,
    ) { SavedValue.IntV(it) }

    override suspend fun distanceLimit(): Pair<Boolean, Int?>? {
        val enabled = read(KeyTools.createKey(FlightControllerKey.KeyDistanceLimitEnabled)) ?: return null
        return enabled to read(KeyTools.createKey(FlightControllerKey.KeyDistanceLimit))
    }

    override suspend fun distanceLimitRange(): IntRange? {
        val r = read(KeyTools.createKey(FlightControllerKey.KeyDistanceLimitRange)) ?: return null
        val min = r.min ?: return null
        val max = r.max ?: return null
        return min..max
    }

    override suspend fun setDistanceLimit(m: Int) = change(
        SettingIds.DISTANCE_LIMIT, KeyTools.createKey(FlightControllerKey.KeyDistanceLimit), m,
    ) { SavedValue.IntV(it) }

    override suspend fun setHomeToAircraftLocation() = suspendCancellableCoroutine<Unit> { cont ->
        KeyManager.getInstance().performAction(
            KeyTools.createKey(FlightControllerKey.KeyHomeLocationUsingCurrentAircraftLocation),
            object : CommonCallbacks.CompletionCallbackWithParam<EmptyMsg> {
                override fun onSuccess(t: EmptyMsg?) { if (cont.isActive) cont.resume(Unit) }
                override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resumeWithException(DjiReturnHomeException(error)) }
            },
        )
    }

    private suspend fun <T : Any> change(id: String, key: DJIKey<T>, value: T, toSaved: (T) -> SavedValue?) =
        recorder.change(id, read = { read(key) }, write = { v -> write(key, v) }, value = value, toSaved = toSaved)

    private suspend fun <T> read(key: DJIKey<T>): T? = suspendCancellableCoroutine { cont ->
        KeyManager.getInstance().getValue(key, object : CommonCallbacks.CompletionCallbackWithParam<T> {
            override fun onSuccess(t: T) { if (cont.isActive) cont.resume(t) }
            override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resume(null) }
        })
    }

    private suspend fun <T> write(key: DJIKey<T>, value: T) = suspendCancellableCoroutine<Unit> { cont ->
        KeyManager.getInstance().setValue(key, value, object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
            override fun onFailure(error: IDJIError) { if (cont.isActive) cont.resumeWithException(DjiReturnHomeException(error)) }
        })
    }
}
