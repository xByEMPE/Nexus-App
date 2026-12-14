package mx.com.nexusio.fly.drone.settings

import android.content.Context

/** Instancia única de la restauración pendiente (guardada en el teléfono) y de su restaurador. */
object DroneRestoreProvider {
    private const val PREFS = "Nexus_Drone_Restore"
    private const val KEY = "pending"

    @Volatile
    private var store: PendingDroneRestore? = null

    fun store(ctx: Context): PendingDroneRestore =
        store ?: synchronized(this) { store ?: create(ctx.applicationContext).also { store = it } }

    fun restorer(ctx: Context): DroneRestorer = DroneRestorer(store(ctx), DjiDroneRestorePort())

    private fun create(app: Context): PendingDroneRestore {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return PendingDroneRestore(object : RestoreStorage {
            override fun load(): String? = prefs.getString(KEY, null)
            override fun save(json: String) { prefs.edit().putString(KEY, json).commit() }
        })
    }
}
