package mx.com.nexusio.fly.drone.settings

import android.content.Context

/**
 * Instancia única de la restauración pendiente (guardada en el teléfono), de su restaurador y del [coordinator]
 * (cerrojo y «misión activa») que comparten todos: puertos de misión, restaurador y Ajustes.
 */
object DroneRestoreProvider {
    private const val PREFS = "Nexus_Drone_Restore"
    private const val KEY = "pending"

    /** Único para todo el proceso: cualquier escritura de restauración o de misión pasa por él. */
    val coordinator = RestoreCoordinator()

    @Volatile
    private var store: PendingDroneRestore? = null

    fun store(ctx: Context): PendingDroneRestore =
        store ?: synchronized(this) { store ?: create(ctx.applicationContext).also { store = it } }

    fun restorer(ctx: Context): DroneRestorer = DroneRestorer(store(ctx), DjiDroneRestorePort(), coordinator)

    private fun create(app: Context): PendingDroneRestore {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return PendingDroneRestore(object : RestoreStorage {
            override fun load(): String? = prefs.getString(KEY, null)
            override fun save(json: String) { prefs.edit().putString(KEY, json).commit() }
        })
    }
}
