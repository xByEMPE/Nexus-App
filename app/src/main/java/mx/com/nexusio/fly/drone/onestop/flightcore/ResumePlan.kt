package mx.com.nexusio.fly.drone.onestop.flightcore

import org.json.JSONArray
import org.json.JSONObject

/** Una cara de una pala (un recorrido de inspección). */
data class PathKey(val blade: BladePosition, val path: PathIndex)

/**
 * Reanudación tras un cambio de batería: la misión continúa desde el inicio de la cara donde se interrumpió.
 *
 * Con las mismas 5 medidas sale exactamente el mismo plan, así que se recalcula con las GUARDADAS (con otras, aunque
 * solo estén trasladadas, puede cambiar el número de waypoints en casos límite). Entre vuelos la posición del dron se
 * corre (GNSS sin RTK, y la altitud es relativa al nuevo despegue): el piloto vuelve a medir SOLO el buje y el plan
 * entero se traslada esa diferencia ([shiftToNewHub] + [translate]). La forma de la turbina y del plan no cambian.
 */
object ResumePlan {
    /** Si el buje medido de nuevo cae más lejos que esto del anterior, no es la misma turbina o se apuntó a otra parte. */
    const val MAX_SHIFT_M = 10.0

    /** Pasadas estas horas ya no se ofrece reanudar: el rotor pudo haberse movido. */
    const val MAX_AGE_HOURS = 24

    data class Shifted(val measurements: Map<TurbineMeasurementLocation, TurbineMeasurementPoint>, val shift: Vec3)

    private fun aimed(p: TurbineMeasurementPoint): GeoPoint = p.toGeo(DroneLocationHelper.worldOrigin(p.droneLocation))

    /** Traslada las medidas guardadas para que el buje anterior coincida con el que se acaba de medir. */
    fun shiftToNewHub(
        saved: Map<TurbineMeasurementLocation, TurbineMeasurementPoint>, newHub: TurbineMeasurementPoint,
    ): Shifted {
        val oldAim = aimed(saved.getValue(TurbineMeasurementLocation.SPINNER))
        val shift = GeoMath.toLocal(oldAim, aimed(newHub))
        val moved = saved.mapValues { (_, m) ->
            val dl = m.droneLocation
            val g = GeoMath.toGeo(GeoPoint(dl.latitude!!, dl.longitude!!, dl.altitude!!), shift)
            m.copy(droneLocation = DroneLocation(g.lat, g.lon, g.alt))
        }
        return Shifted(moved, shift)
    }

    /** El mismo plan desplazado [shift] metros (este, norte, arriba): mismos waypoints locales, otro origen. */
    fun translate(r: MissionPipeline.Result, shift: Vec3): MissionPipeline.Result {
        val origin = GeoMath.toGeo(r.worldOrigin, shift)
        return r.copy(worldOrigin = origin, waypoints = r.localWaypoints.map { WaypointGeo.from(origin, it) })
    }

    /** Caras del plan en el orden de vuelo. */
    fun paths(waypoints: List<WaypointGeo>): List<PathKey> =
        waypoints.filter { it.pathType == PathType.INSPECTION }.map { PathKey(it.bladePosition, it.pathIndex) }.distinct()

    /**
     * Cara desde la que se reanuda: la de la última foto guardada ([lastSeq], numeración del plan completo) si quedó a
     * medias, o la siguiente si esa cara se terminó. null = no queda nada por volar.
     */
    fun pendingPath(waypoints: List<WaypointGeo>, lastSeq: Int): PathKey? {
        val order = paths(waypoints)
        val planned = PlannedPhoto.fromPlan(waypoints)
        val last = planned.firstOrNull { it.seq == lastSeq } ?: return order.firstOrNull()
        val key = PathKey(last.bladePosition, last.pathIndex)
        val lastOfPath = planned.last { it.bladePosition == key.blade && it.pathIndex == key.path }.seq
        return if (lastSeq < lastOfPath) key else order.getOrNull(order.indexOf(key) + 1)
    }

    /**
     * Primer waypoint a volar: el inicio de [pendingPath] más los waypoints de traslado que llevan hasta él (la ruta de
     * entrada que el plan ya tenía calculada). null = no queda nada por volar.
     */
    fun startIndex(waypoints: List<WaypointGeo>, lastSeq: Int): Int? {
        val key = pendingPath(waypoints, lastSeq) ?: return null
        var i = waypoints.indexOfFirst { it.pathType == PathType.INSPECTION && it.bladePosition == key.blade && it.pathIndex == key.path }
        while (i > 0 && waypoints[i - 1].pathType != PathType.INSPECTION) i--
        return i
    }

    /** Fotos del plan completo que quedan antes de [start]: la numeración del tramo reanudado sigue desde ahí. */
    fun photosBefore(waypoints: List<WaypointGeo>, start: Int): Int =
        waypoints.take(start).sumOf { w -> w.waypointActions.count { it.takePhoto } }

    /** El plan desde [start] hasta el final, con los índices de waypoint desde 0 (los del KMZ que se sube). */
    fun slice(r: MissionPipeline.Result, start: Int): MissionPipeline.Result = r.copy(
        waypoints = r.waypoints.drop(start).mapIndexed { i, w -> w.copy(index = i) },
        localWaypoints = r.localWaypoints.drop(start).mapIndexed { i, w -> w.reIndex(i) },
    )
}

/** Lo necesario para reanudar una inspección interrumpida; se guarda en disco tras cada foto. */
data class ResumeState(
    val savedAtMs: Long,
    val projectId: String?,
    val turbine: String?,
    val droneKey: String,
    val cameraFov: CameraFov,
    val usesRtk: Boolean,
    val bladeLengthM: Double,
    val hubHeightM: Double,
    val blade12: String, val blade4: String, val blade8: String,
    val measurements: Map<TurbineMeasurementLocation, TurbineMeasurementPoint>,
    /** Última foto guardada, en la numeración del plan completo (0 = ninguna). */
    val lastSeq: Int,
    val totalPhotos: Int,
    /** Archivos de resultado de los vuelos ya hechos de esta inspección. */
    val resultFiles: List<String>,
) {
    /** ¿Sirve este estado para la inspección que se está abriendo ahora? */
    fun matches(
        projectId: String?, turbine: String?, droneKey: String, fov: CameraFov, bladeLengthM: Double, hubHeightM: Double,
        blade12: String, blade4: String, blade8: String, nowMs: Long,
    ): Boolean =
        this.projectId == projectId && this.turbine == turbine && this.droneKey == droneKey && this.cameraFov == fov &&
            this.bladeLengthM == bladeLengthM && this.hubHeightM == hubHeightM &&
            this.blade12 == blade12 && this.blade4 == blade4 && this.blade8 == blade8 &&
            lastSeq in 1 until totalPhotos && measurements.size == TurbineMeasurementLocation.values().size &&
            nowMs - savedAtMs in 0..ResumePlan.MAX_AGE_HOURS * 3_600_000L

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1).put("savedAtMs", savedAtMs).put("projectId", projectId ?: JSONObject.NULL).put("turbine", turbine ?: JSONObject.NULL)
        .put("droneKey", droneKey).put("fov", JSONArray(listOf(cameraFov.horizontal, cameraFov.vertical, cameraFov.diagonal)))
        .put("usesRtk", usesRtk).put("bladeLengthM", bladeLengthM).put("hubHeightM", hubHeightM)
        .put("blade12", blade12).put("blade4", blade4).put("blade8", blade8)
        .put("lastSeq", lastSeq).put("totalPhotos", totalPhotos).put("resultFiles", JSONArray(resultFiles))
        .put("measurements", JSONObject().apply {
            measurements.forEach { (k, m) ->
                put(k.name, JSONObject().put("lat", m.droneLocation.latitude).put("lon", m.droneLocation.longitude).put("alt", m.droneLocation.altitude)
                    .put("heading", m.headingDeg).put("pitch", m.pitchDeg).put("distance", m.distance))
            }
        })

    companion object {
        /** null si el archivo no es de esta versión o está dañado. */
        fun fromJson(text: String): ResumeState? = runCatching {
            val o = JSONObject(text)
            if (o.getInt("version") != 1) return null
            val fov = o.getJSONArray("fov")
            val ms = o.getJSONObject("measurements")
            ResumeState(
                o.getLong("savedAtMs"), o.optString("projectId").takeUnless { o.isNull("projectId") }, o.optString("turbine").takeUnless { o.isNull("turbine") },
                o.getString("droneKey"), CameraFov(fov.getDouble(0), fov.getDouble(1), fov.getDouble(2)),
                o.getBoolean("usesRtk"), o.getDouble("bladeLengthM"), o.getDouble("hubHeightM"),
                o.getString("blade12"), o.getString("blade4"), o.getString("blade8"),
                ms.keys().asSequence().associate { k ->
                    val m = ms.getJSONObject(k)
                    TurbineMeasurementLocation.valueOf(k) to TurbineMeasurementPoint(
                        DroneLocation(m.getDouble("lat"), m.getDouble("lon"), m.getDouble("alt")), m.getDouble("heading"), m.getDouble("pitch"), m.getDouble("distance"))
                },
                o.getInt("lastSeq"), o.getInt("totalPhotos"),
                o.getJSONArray("resultFiles").let { a -> (0 until a.length()).map(a::getString) },
            )
        }.getOrNull()
    }
}
