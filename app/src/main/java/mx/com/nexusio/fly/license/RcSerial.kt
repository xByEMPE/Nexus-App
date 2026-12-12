package mx.com.nexusio.fly.license

import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.key.RemoteControllerKey
import dji.v5.manager.KeyManager

/** Seriales del equipo conectado; `null` si no hay conexión o el valor viene vacío. */
interface RcSerialSource {
    fun rcSerial(): String?
    fun aircraftSerial(): String?
}

/** Lee los seriales del MSDK de DJI (valores en caché del KeyManager: rápido, apto para el hilo principal). */
object DjiSerials : RcSerialSource {

    override fun rcSerial(): String? = read { KeyManager.getInstance().getValue(KeyTools.createKey(RemoteControllerKey.KeySerialNumber)) }

    override fun aircraftSerial(): String? =
        read { KeyManager.getInstance().getValue(KeyTools.createKey(FlightControllerKey.KeySerialNumber)) }

    private inline fun read(get: () -> String?): String? = try {
        get()?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        null
    }
}
