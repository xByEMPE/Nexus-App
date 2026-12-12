package mx.com.nexusio.fly.drone.onestop.flightcore.sim

import mx.com.nexusio.fly.drone.onestop.CaptureProfile
import mx.com.nexusio.fly.drone.onestop.LaserMeasurementSampler
import mx.com.nexusio.fly.drone.onestop.MeasurementDistanceSource
import mx.com.nexusio.fly.drone.onestop.MeasurementSensor
import mx.com.nexusio.fly.drone.onestop.SensorProfile
import mx.com.nexusio.fly.drone.onestop.VisionSectors
import mx.com.nexusio.fly.drone.onestop.flightcore.Angle
import mx.com.nexusio.fly.drone.onestop.flightcore.BladePosition
import mx.com.nexusio.fly.drone.onestop.flightcore.BladeTwist
import mx.com.nexusio.fly.drone.onestop.flightcore.CameraFov
import mx.com.nexusio.fly.drone.onestop.flightcore.ComponentIndex
import mx.com.nexusio.fly.drone.onestop.flightcore.DroneLocation
import mx.com.nexusio.fly.drone.onestop.flightcore.GeoMath
import mx.com.nexusio.fly.drone.onestop.flightcore.GeoPoint
import mx.com.nexusio.fly.drone.onestop.flightcore.GimbalLimits
import mx.com.nexusio.fly.drone.onestop.flightcore.InspectionDefinition
import mx.com.nexusio.fly.drone.onestop.flightcore.MissionPipeline
import mx.com.nexusio.fly.drone.onestop.flightcore.PathIndex
import mx.com.nexusio.fly.drone.onestop.flightcore.PathType
import mx.com.nexusio.fly.drone.onestop.flightcore.PauseTiming
import mx.com.nexusio.fly.drone.onestop.flightcore.ReturnHomeSafety
import mx.com.nexusio.fly.drone.onestop.flightcore.TurbineMeasurementLocation
import mx.com.nexusio.fly.drone.onestop.flightcore.TurbineMeasurementPoint
import mx.com.nexusio.fly.drone.onestop.flightcore.Vec3
import mx.com.nexusio.fly.drone.onestop.flightcore.VirtualTurbineScene
import mx.com.nexusio.fly.drone.onestop.flightcore.Waypoint3D
import mx.com.nexusio.fly.drone.onestop.flightcore.WindTurbine
import mx.com.nexusio.fly.drone.onestop.job.DroneCatalog
import mx.com.nexusio.fly.drone.onestop.job.TurbineDimensionsBuilder
import java.io.File
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Estudio del método One Stop para el informe HTML (`build/sim-output/onestop-study.json`):
 * Matrice 4E y Matrice 400 + Zenmuse P1 50 mm, palas de 40, 56, 67 y 87 m, un día ideal y tres vientos irregulares
 * acotados a 12 m/s, y pérdidas de enlace (microcorte, reconexión durante la vuelta a casa y sin reconexión).
 *
 * Usa el mismo código que la app: dimensiones genéricas de [TurbineDimensionsBuilder] (sin .job), las 5 mediciones con
 * el sensor de cada equipo ([SensorProfile]), el plan de [MissionPipeline] con `stopAtEach` de [CaptureProfile], la
 * pausa del gimbal del M4E y la altura de RTH por tramo de [ReturnHomeSafety].
 */
class OneStopStudyTest {
    private data class TurbineCase(val blade: Double, val hub: Double) {
        val id get() = "p${blade.toInt()}"
        val name get() = "Pala ${blade.toInt()} m · buje ${hub.toInt()} m"
        val dims get() = TurbineDimensionsBuilder.build(blade, hub, null)
    }

    private data class DroneCase(
        val id: String, val name: String, val camera: String, val droneKey: String, val payload: String?,
        val fov: CameraFov, val hoverEnduranceMin: Double, val stopDwellS: Double, val gimbal: GimbalLimits,
    ) {
        val sensor get() = SensorProfile.forEquipment(droneKey, payload)
        val capture get() = CaptureProfile.forEquipment(droneKey, payload)
    }

    private data class WindCase(
        val id: String, val name: String, val description: String,
        val meanMps: Double, val ti: Double, val tau: Double, val seeds: Int, val dirSpreadDeg: Double,
    )

    private val turbines = listOf(TurbineCase(40.0, 80.0), TurbineCase(56.0, 100.0), TurbineCase(67.0, 120.0), TurbineCase(87.0, 150.0))
    private val drones = listOf(
        DroneCase("m4e", "Matrice 4E", "Tele media 70 mm (zoom 3×, 48 MP), obturador electrónico. Mide con láser.",
            "Matrice_4E", null, DroneCatalog.fovFromDiagonal(35.0, 4.0 to 3.0), hoverEnduranceMin = 42.0, stopDwellS = 1.0,
            gimbal = GimbalLimits(maxPitchUp = 35.0, maxPitchDown = 90.0)),
        DroneCase("m400p1", "Matrice 400 + Zenmuse P1 50 mm", "P1 con lente de 50 mm (45 MP, full frame 3:2). Mide con sensores de visión.",
            "Matrice_400", "Zenmuse_P1", DroneCatalog.fovFromDiagonal(46.8, 3.0 to 2.0), hoverEnduranceMin = 53.0, stopDwellS = 2.0,
            gimbal = GimbalLimits(maxPitchUp = 30.0, maxPitchDown = 90.0)),
    )
    private val winds = listOf(
        WindCase("ideal", "Día ideal", "Brisa de 2 m/s, turbulencia 5 %", 2.0, 0.05, 8.0, 3, 0.0),
        WindCase("irr6", "Irregular moderado", "Media 6 m/s, turbulencia 30 %, ráfagas de ~4 s, dirección ±25°, tope 12 m/s", 6.0, 0.30, 4.0, 10, 25.0),
        WindCase("irr9", "Irregular fuerte", "Media 9 m/s, turbulencia 25 %, ráfagas de ~4 s, dirección ±25°, tope 12 m/s", 9.0, 0.25, 4.0, 10, 25.0),
        WindCase("irr11", "Irregular al límite", "Media 11 m/s, turbulencia 20 %, ráfagas de ~4 s, dirección ±25°, tope 12 m/s", 11.0, 0.20, 4.0, 10, 25.0),
    )

    private val maxWind = 12.0
    private val towerBase = GeoPoint(16.5, -95.0, 0.0)
    private val home = Vec3(0.0, 60.0, 0.0)
    private val lowBattery = 25.0
    private val failsafeDelayS = 3.0
    private val reconnectAfterS = 25.0
    private val batterySwapS = 180.0
    private val planUploadS = 75.0
    private val idPhotoS = 30.0
    private val aimS = 10.0
    private val manualSpeed = 3.0
    private val climbSpeed = 4.0
    private val transitSpeed = 5.0

    private fun windModel(w: WindCase, seed: Long): WindModel {
        val from = if (w.dirSpreadDeg == 0.0) 0.0 else w.dirSpreadDeg * (2.0 * java.util.Random(seed * 7919L).nextDouble() - 1.0)
        return WindModel(w.meanMps, from, turbulenceIntensity = w.ti, gustTimeConstSec = w.tau, seed = seed,
            lateralTurbulenceRatio = 0.7, maxSpeedMps = maxWind)
    }

    /** %/s: autonomía en vuelo estacionario sin viento; el viento sube el consumo (supuesto: +50 % a 12 m/s, cuadrático). */
    private fun drain(d: DroneCase) = { w: Double -> 100.0 / (d.hoverEnduranceMin * 60.0) * (1.0 + 0.5 * (w / 12.0) * (w / 12.0)) }

    // ───────── medición (como la app) y plan ─────────

    private fun measure(s: VirtualTurbineScene, sensor: SensorProfile, from: Vec3, target: Vec3): Pair<TurbineMeasurementPoint, Double> {
        val v = target - from
        val yaw = Angle.normalize(Math.toDegrees(atan2(v.x, v.y)), -180.0, 180.0)
        val g = GeoMath.toGeo(s.towerBase, from)
        val loc = DroneLocation(g.lat, g.lon, g.alt)
        val source = MeasurementDistanceSource(sensor)
        val sampler = LaserMeasurementSampler(LaserMeasurementSampler.Config(maxDistance = sensor.maxMeasurementDistanceM))
        for (i in 0 until 1000) {
            val laser = if (sensor.sensor == MeasurementSensor.LASER) s.laserDistance(g, yaw, 0.0).toDouble() else -1.0
            val mm = (0 until 180).map { k ->
                val d = s.forwardObstacle(g, yaw + (k + 0.5) * 2.0, maxRange = 30.0)
                if (d > 0f) (d * 1000).roundToInt() else 60_000
            }
            val reading = when (val r = source.evaluate(laser, VisionSectors.fromMillimeters(mm), 0.0)) {
                is MeasurementDistanceSource.Result.Ok -> LaserMeasurementSampler.Reading(true, r.distanceM, loc, yaw + r.bearingOffsetDeg, 0.0, true)
                is MeasurementDistanceSource.Result.Rejected -> LaserMeasurementSampler.Reading(true, r.distanceM, loc, yaw, 0.0, true, rejected = true)
                MeasurementDistanceSource.Result.NoReading -> LaserMeasurementSampler.Reading(false, -1.0, loc, yaw, 0.0, true)
            }
            when (val st = sampler.tick(reading, i * 100L)) {
                is LaserMeasurementSampler.Status.Success -> return st.point to (i + 1) * 0.1
                is LaserMeasurementSampler.Status.Failure -> error("medición fallida: $st")
                else -> Unit
            }
        }
        error("la medición no terminó")
    }

    private class Plan(
        val result: MissionPipeline.Result, val waypoints: List<Waypoint3D>, val stops: List<Boolean>,
        val measurePos: List<Vec3>, val measureS: List<Double>, val schedule: ReturnHomeSafety.Schedule,
    )

    private val measureOrder = listOf(
        TurbineMeasurementLocation.SPINNER, TurbineMeasurementLocation.TIP_12, TurbineMeasurementLocation.BOTTOM_12,
        TurbineMeasurementLocation.TIP_4, TurbineMeasurementLocation.TIP_8,
    )

    private fun plan(s: VirtualTurbineScene, d: DroneCase): Plan {
        val t = s.turbine
        val front = Vec3(t.turbineDirection.x, t.turbineDirection.y, 0.0).normalize()
        fun along(b: BladePosition, r: Double) = t.bladeRoot + t.bladeAxisDirection(b) * r
        val len = s.dims.bladeLength
        val targets = mapOf(
            TurbineMeasurementLocation.SPINNER to t.spinner - t.rotorAxisDirection * 1.0,
            TurbineMeasurementLocation.TIP_12 to along(BladePosition.TWELVE, len * 0.9),
            TurbineMeasurementLocation.BOTTOM_12 to along(BladePosition.TWELVE, 6.0),
            TurbineMeasurementLocation.TIP_4 to along(BladePosition.FOUR, len * 0.9),
            TurbineMeasurementLocation.TIP_8 to along(BladePosition.EIGHT, len * 0.9),
        )
        val pos = measureOrder.map { targets.getValue(it) + front * 5.0 }
        val measured = measureOrder.mapIndexed { i, loc -> loc to measure(s, d.sensor, pos[i], targets.getValue(loc)) }
        val m = measured.associate { it.first to it.second.first }
        val r = MissionPipeline.plan(
            firstDroneLocation = m.getValue(TurbineMeasurementLocation.SPINNER).droneLocation, measurements = m, dimensions = s.dims,
            definition = InspectionDefinition(), bladeTwistInput = BladeTwist.default(), cam = d.fov, gimbal = GimbalLimits(),
            rtkSetting = null, stopAtEach = d.capture.stopAtEachWaypoint,
            blade4 = ComponentIndex.B, blade12 = ComponentIndex.A, blade8 = ComponentIndex.C,
        )
        val stops = r.waypoints.map { it.stop || it.isFirstInspectionPathPoint || it.isLastInspectionPathPoint }
        val settle = d.capture.gimbalSettleHoverS
        val wps = VirtualPilot.inSceneFrame(s, r).mapIndexed { i, w ->
            var extra = 0.0
            if (settle > 0 && w.pauseTiming != PauseTiming.BEFORE && w.actions.any { it.rotateGimbal && it.takePhoto }) extra += settle
            if (stops.getOrElse(i) { false }) extra += d.stopDwellS
            if (extra > 0) w.copy(pauseTiming = if (w.pauseTiming == PauseTiming.UNDEFINED) PauseTiming.AFTER else w.pauseTiming, pauseDrone = w.pauseDrone + extra) else w
        }
        val schedule = ReturnHomeSafety.schedule(t, wps.map { it.point }, home,
            ReturnHomeSafety.Heights(ReturnHomeSafety.DJI_MIN_RTH_HEIGHT_M, ReturnHomeSafety.climbHeightAboveHomeM(t, home)))
        return Plan(r, wps, stops, pos, measured.map { it.second.second }, schedule)
    }

    private fun preMission(p: Plan): List<Pair<String, Double>> {
        val first = p.measurePos[0]
        val takeoff = first.z / climbSpeed + hypot(first.x - home.x, first.y - home.y) / transitSpeed
        var meas = 0.0
        var prev = first
        for (k in p.measurePos.indices) {
            meas += (p.measurePos[k] - prev).norm / manualSpeed + aimS + p.measureS[k]
            prev = p.measurePos[k]
        }
        return listOf("Despegue y ascenso" to takeoff, "Foto ID" to idPhotoS, "Medición de 5 puntos" to meas, "Plan, revisión, brillo y subida" to planUploadS)
    }

    // ───────── desglose por pala ─────────

    private fun bladeLabel(b: BladePosition) = when (b) {
        BladePosition.TWELVE -> "Pala A (12 h)"
        BladePosition.FOUR -> "Pala B (4 h)"
        BladePosition.EIGHT -> "Pala C (8 h)"
        BladePosition.UNDEFINED -> "Entrada / salida"
    }

    private fun faceLabel(p: PathIndex) = when (p) {
        PathIndex.LE -> "Borde de ataque"
        PathIndex.PS -> "Intradós (presión)"
        PathIndex.TE -> "Borde de salida"
        PathIndex.SS -> "Extradós (succión)"
        PathIndex.UNDEFINED -> "Otros"
    }

    private fun segmentOf(w: Waypoint3D) = when {
        w.pathType == PathType.BLADE_TRANSFER -> "Cambio de pala"
        else -> bladeLabel(w.bladePosition)
    }

    private fun subOf(w: Waypoint3D) = when (w.pathType) {
        PathType.INSPECTION -> faceLabel(w.pathIndex)
        PathType.PATH_TRANSFER -> "Traslado entre caras"
        PathType.BLADE_TRANSFER -> "Traslado"
        PathType.UNDEFINED -> "Otros"
    }

    private class Breakdown(val segments: LinkedHashMap<String, LinkedHashMap<String, Double>>, val photos: Map<String, Int>)

    private fun breakdown(r: SimReport, wps: List<Waypoint3D>): Breakdown {
        val seg = LinkedHashMap<String, LinkedHashMap<String, Double>>()
        for (k in 1 until r.samples.size) {
            val s = r.samples[k]
            val w = wps[s.nextWaypoint.coerceIn(0, wps.lastIndex)]
            val m = seg.getOrPut(segmentOf(w)) { LinkedHashMap() }
            m[subOf(w)] = (m[subOf(w)] ?: 0.0) + (s.t - r.samples[k - 1].t)
        }
        val photos = r.photos.groupingBy { segmentOf(wps[it.waypoint]) }.eachCount()
        return Breakdown(seg, photos)
    }

    /** Distancia a la superficie de la turbina en cada foto, por pala y por tramo de la pala (0–25 %, …, 75–100 % del largo). */
    private fun distanceStats(r: SimReport, t: WindTurbine, wps: List<Waypoint3D>): Map<String, List<DoubleArray>> {
        val out = LinkedHashMap<String, Array<MutableList<Double>>>()
        for (ph in r.photos) {
            val b = wps[ph.waypoint].bladePosition
            if (b == BladePosition.UNDEFINED) continue
            val frac = ((ph.pos - t.bladeRoot) dot t.bladeAxisDirection(b)) / t.dims.bladeLength
            val bin = min(3, max(0, floor(frac * 4).toInt()))
            out.getOrPut(bladeLabel(b)) { Array(4) { ArrayList() } }[bin] += t.distance(ph.pos).first
        }
        return out.mapValues { (_, bins) ->
            bins.map { l -> if (l.isEmpty()) doubleArrayOf(Double.NaN, Double.NaN, Double.NaN, 0.0) else doubleArrayOf(l.min(), l.average(), l.max(), l.size.toDouble()) }
        }
    }

    /**
     * Veces que la vigilancia de proximidad de la app pausaría la misión ([mx.com.nexusio.fly.drone.onestop.ProximityGuard]:
     * < 4 m durante 3 lecturas a 20 Hz = 0.15 s). El simulador no aplica la pausa: cuenta cuántas veces actuaría.
     */
    private fun proximityEvents(r: SimReport, limitM: Double = 4.0, confirmS: Double = 0.15): Int {
        var events = 0; var since: Double? = null; var latched = false
        for (s in r.samples) {
            if (s.distance < limitM) {
                if (since == null) since = s.t
                if (!latched && s.t - since + 0.1 >= confirmS) { events++; latched = true }
            } else { since = null; latched = false }
        }
        return events
    }

    // ───────── JSON ─────────

    private fun n(v: Double, dec: Int = 2) = if (v.isFinite()) String.format(Locale.ROOT, "%.${dec}f", v) else "null"
    private fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    private fun v3(v: Vec3) = "[${n(v.x, 1)},${n(v.y, 1)},${n(v.z, 1)}]"

    private val stateNames = mapOf(
        "MISSION" to "misión", "HOVER_NO_LINK" to "estacionario sin enlace", "RTH_CLIMB" to "subida de la vuelta a casa",
        "RTH_CRUISE" to "recta a casa", "RTH_DESCENT" to "descenso sobre casa", "BLOCKED" to "vuelta a casa frenada",
        "FORCED_LANDING" to "aterrizaje forzado", "LANDED" to "aterrizado", "CONTACT" to "contacto",
    )

    private class Tel(val t: Double, val p: Vec3, val d: Double, val bat: Double, val wind: Double, val seg: String, val st: String)

    private fun telJson(tel: List<Tel>, segNames: List<String>): String = buildString {
        append("{\"t\":[${tel.joinToString(",") { n(it.t, 0) }}],")
        append("\"x\":[${tel.joinToString(",") { n(it.p.x, 1) }}],\"y\":[${tel.joinToString(",") { n(it.p.y, 1) }}],\"z\":[${tel.joinToString(",") { n(it.p.z, 1) }}],")
        append("\"d\":[${tel.joinToString(",") { n(it.d, 2) }}],\"bat\":[${tel.joinToString(",") { n(it.bat, 1) }}],\"w\":[${tel.joinToString(",") { n(it.wind, 1) }}],")
        append("\"seg\":[${tel.joinToString(",") { segNames.indexOf(it.seg).toString() }}],\"st\":[${tel.joinToString(",") { q(it.st) }}]}")
    }

    private fun missionTel(r: SimReport, wps: List<Waypoint3D>, d: DroneCase, t0: Double, bat0: Double, every: Double): Pair<List<Tel>, Double> {
        val dr = drain(d)
        var bat = bat0; var last = 0.0; var next = 0.0
        val out = ArrayList<Tel>()
        for (s in r.samples) {
            bat -= dr(s.windMps) * (s.t - last); last = s.t
            if (s.t + 1e-9 >= next || s === r.samples.last()) {
                out += Tel(t0 + s.t, s.pos, s.distance, bat, s.windMps, segmentOf(wps[s.nextWaypoint.coerceIn(0, wps.lastIndex)]), "MISION")
                next = floor(s.t / every) * every + every
            }
        }
        return out to bat
    }

    private fun lossTel(r: LinkLossResult, w: WindModel?, every: Double): List<Tel> {
        val out = ArrayList<Tel>()
        var next = 0.0
        for (s in r.samples) if (s.t + 1e-9 >= next || s === r.samples.last()) {
            out += Tel(s.t, s.pos, s.distance, s.battery, w?.speedAt(s.pos.z) ?: 0.0, "Vuelta a casa", s.state.name)
            next = floor(s.t / every) * every + every
        }
        return out
    }

    @Test
    fun exportStudy() {
        val segNames = listOf("Entrada / salida", "Pala A (12 h)", "Pala B (4 h)", "Pala C (8 h)", "Cambio de pala", "Vuelta a casa")
        val sb = StringBuilder()
        val console = ArrayList<String>()
        sb.append("{\"generated\":${q(java.time.LocalDateTime.now().withNano(0).toString())},\"home\":${v3(home)},")
        sb.append("\"params\":{\"lowBattery\":$lowBattery,\"failsafeDelayS\":$failsafeDelayS,\"reconnectAfterS\":$reconnectAfterS,\"batterySwapS\":$batterySwapS,")
        sb.append("\"planUploadS\":$planUploadS,\"idPhotoS\":$idPhotoS,\"aimS\":$aimS,\"manualSpeed\":$manualSpeed,\"climbSpeed\":$climbSpeed,\"transitSpeed\":$transitSpeed,\"maxWind\":$maxWind},")
        sb.append("\"segNames\":[${segNames.joinToString(",") { q(it) }}],")
        sb.append("\"winds\":[${winds.joinToString(",") { "{\"id\":${q(it.id)},\"name\":${q(it.name)},\"desc\":${q(it.description)},\"mean\":${n(it.meanMps, 0)},\"seeds\":${it.seeds}}" }}],")
        sb.append("\"drones\":[${drones.joinToString(",") { d ->
            "{\"id\":${q(d.id)},\"name\":${q(d.name)},\"camera\":${q(d.camera)},\"endurance\":${n(d.hoverEnduranceMin, 0)},\"stopAtEach\":${d.capture.stopAtEachWaypoint}," +
                "\"fov\":[${n(d.fov.horizontal, 1)},${n(d.fov.vertical, 1)},${n(d.fov.diagonal, 1)}],\"sensor\":${q(if (d.sensor.sensor == MeasurementSensor.LASER) "Láser" else "Visión")}," +
                "\"settle\":${n(d.capture.gimbalSettleHoverS, 1)},\"stopDwell\":${n(d.stopDwellS, 1)}}"
        }}],")
        sb.append("\"turbines\":[${turbines.joinToString(",") { "{\"id\":${q(it.id)},\"name\":${q(it.name)},\"blade\":${n(it.blade, 0)},\"hub\":${n(it.hub, 0)}}" }}],")
        sb.append("\"cases\":[")
        var firstCase = true
        for (tc in turbines) for (dc in drones) {
            val scene = VirtualTurbineScene(towerBase, tc.dims, facingDeg = 0.0, laserNoiseSigmaM = 0.05)
            val t = scene.turbine
            val p = plan(scene, dc)
            val dr = drain(dc)
            val pre = preMission(p)
            val preTotal = pre.sumOf { it.second }
            if (!firstCase) sb.append(",")
            firstCase = false
            sb.append("{\"turbine\":${q(tc.id)},\"drone\":${q(dc.id)},")
            sb.append("\"solids\":[${t.collisionSolids.joinToString(",") { c -> "{\"n\":${q(c.name)},\"a\":${v3(c.base)},\"b\":${v3(c.top)},\"ra\":${n(c.rBase)},\"rb\":${n(c.rTop)}}" }}],")
            sb.append("\"waypoints\":[${p.waypoints.mapIndexed { i, w -> "[${n(w.point.x, 1)},${n(w.point.y, 1)},${n(w.point.z, 1)},${segNames.indexOf(segmentOf(w))},${if (w.actions.any { it.takePhoto }) 1 else 0},${if (p.stops[i]) 1 else 0}]" }.joinToString(",")}],")
            sb.append("\"photoActions\":${p.waypoints.sumOf { w -> w.actions.count { it.takePhoto } }},\"stops\":${p.stops.count { it }},")
            sb.append("\"rthLevel\":${p.schedule.heights.levelM},\"rthClimb\":${p.schedule.heights.climbM},\"rthClimbWps\":${p.schedule.profiles.count { it == ReturnHomeSafety.Profile.CLIMB }},")
            sb.append("\"measure\":[${measureOrder.indices.joinToString(",") { "{\"loc\":${q(measureOrder[it].name)},\"pos\":${v3(p.measurePos[it])},\"s\":${n(p.measureS[it], 1)}}" }}],")
            sb.append("\"pre\":[${pre.joinToString(",") { "[${q(it.first)},${n(it.second, 0)}]" }}],")

            // ── viento ──
            sb.append("\"winds\":[")
            var baseline: Triple<SimReport, Double, WindModel>? = null   // irr9, semilla 1: base de las pérdidas de enlace
            var idealTotal = 0.0
            winds.forEachIndexed { wi, wc ->
                val runs = (1L..wc.seeds.toLong()).map { seed ->
                    val wm = windModel(wc, seed)
                    seed to FlightSimulator(t, gimbalLimits = dc.gimbal, cam = dc.fov, config = SimConfig(wind = wm, windResistanceMps = maxWind)).run(p.waypoints)
                }
                if (wc.id == "irr9") baseline = Triple(runs.first().second, 0.0, windModel(wc, 1L))
                val (worstSeed, worst) = runs.minBy { it.second.minDistance }
                val wm = windModel(wc, worstSeed)
                val bat0 = 100.0 - dr(wc.meanMps) * preTotal
                val (tel, batEnd) = missionTel(worst, p.waypoints, dc, preTotal, bat0, 2.0)
                val lowAt = tel.firstOrNull { it.bat <= lowBattery }
                val last = worst.samples.last()
                val ret = LinkLossSimulator(t, wm, home, LinkLossConfig(immediateRth = true, rthAltitudeM = p.schedule.heightAt(p.waypoints.lastIndex).toDouble()), dr)
                    .run(last.pos, preTotal + last.t, batEnd)
                val retS = ret.endTime - (preTotal + last.t)
                val total = preTotal + worst.flightTimeSec + retS
                if (wc.id == "ideal") idealTotal = total
                val bd = breakdown(worst, p.waypoints)
                val ds = distanceStats(worst, t, p.waypoints)
                val allD = worst.photos.map { t.distance(it.pos).first }
                val outcome = when {
                    worst.violations.isNotEmpty() -> "Con alertas de seguridad"
                    lowAt != null -> "No cabe en una batería"
                    else -> "Completa y segura"
                }
                if (wi > 0) sb.append(",")
                sb.append("{\"id\":${q(wc.id)},\"worstSeed\":$worstSeed,\"seedMins\":[${runs.joinToString(",") { n(it.second.minDistance) }}],")
                sb.append("\"pauses\":[${runs.joinToString(",") { proximityEvents(it.second).toString() }}],\"brakes\":[${runs.joinToString(",") { proximityEvents(it.second, 3.0, 0.1).toString() }}],")
                sb.append("\"seedTimes\":[${runs.joinToString(",") { n(it.second.flightTimeSec, 0) }}],\"maxWind\":${n(runs.maxOf { it.second.maxWindMps }, 1)},")
                sb.append("\"mission\":${n(worst.flightTimeSec, 0)},\"ret\":${n(retS, 0)},\"total\":${n(total, 0)},\"path\":${n(worst.pathLengthM, 0)},")
                sb.append("\"photos\":${worst.photos.size},\"minD\":${n(worst.minDistance)},\"minC\":${q(worst.minDistanceComponent)},")
                sb.append("\"maxErr\":${n(worst.maxTrackingErrorM)},\"rmsErr\":${n(worst.rmsTrackingErrorM)},")
                sb.append("\"coverage\":{${worst.coverage.entries.joinToString(",") { "${q(bladeLabel(it.key))}:${n(it.value, 3)}" }}},")
                sb.append("\"batStart\":${n(bat0, 1)},\"batMissionEnd\":${n(batEnd, 1)},\"batLand\":${n(ret.endBattery, 1)},\"lowAt\":${lowAt?.let { n(it.t, 0) } ?: "null"},")
                sb.append("\"outcome\":${q(outcome)},\"violations\":[${worst.violations.take(10).joinToString(",") { q(it) }}],")
                sb.append("\"photoD\":{\"min\":${n(allD.minOrNull() ?: Double.NaN)},\"mean\":${n(if (allD.isEmpty()) Double.NaN else allD.average())},\"max\":${n(allD.maxOrNull() ?: Double.NaN)}},")
                sb.append("\"breakdown\":[${bd.segments.entries.joinToString(",") { (k, v) -> "{\"seg\":${q(k)},\"photos\":${bd.photos[k] ?: 0},\"parts\":[${v.entries.joinToString(",") { "[${q(it.key)},${n(it.value, 0)}]" }}]}" }}],")
                sb.append("\"dist\":{${ds.entries.joinToString(",") { (k, bins) -> "${q(k)}:[${bins.joinToString(",") { b -> "[${n(b[0])},${n(b[1])},${n(b[2])},${b[3].toInt()}]" }}]" }}},")
                sb.append("\"tel\":${telJson(tel + lossTel(ret, wm, 2.0), segNames)}}")
                console += "%-4s %-7s %-6s misión=%5.0f s total=%5.0f s fotos=%4d dmin=%5.2f m (%s) bat aterrizaje=%5.1f%% viento máx=%4.1f %s".format(
                    tc.id, dc.id, wc.id, worst.flightTimeSec, total, worst.photos.size, worst.minDistance, worst.minDistanceComponent, ret.endBattery,
                    runs.maxOf { it.second.maxWindMps }, outcome)
            }
            sb.append("],")

            // ── pérdida de enlace (viento irregular fuerte, semilla 1) ──
            val (base, _, wm) = baseline!!
            val bat0 = 100.0 - dr(9.0) * preTotal
            val front = p.waypoints.indices.filter { p.waypoints[it].bladePosition == BladePosition.FOUR && p.waypoints[it].pathIndex == PathIndex.PS }.let { it[it.size / 2] }
            val behind = p.waypoints.indices.filter { p.waypoints[it].bladePosition == BladePosition.TWELVE }.maxBy { t.bladeRoot.y - p.waypoints[it].point.y }
            fun partial(upTo: Int) = FlightSimulator(t, gimbalLimits = dc.gimbal, cam = dc.fov, config = SimConfig(wind = wm, windResistanceMps = maxWind)).run(p.waypoints.subList(0, upTo + 1))

            data class Loss(val id: String, val name: String, val desc: String, val events: List<Pair<Double, String>>, val tel: List<Tel>,
                            val outcome: String, val minD: Double, val minC: String, val landBat: Double, val lostS: Double, val jobTotal: Double, val photosLost: Int)

            val losses = ArrayList<Loss>()
            // 1) Microcorte de 2 s: menos que el retardo de la acción por pérdida; la misión sigue.
            run {
                val lossAt = base.samples.first { it.nextWaypoint >= front }.t
                val (tel, _) = missionTel(base, p.waypoints, dc, preTotal, bat0, 2.0)
                val window = tel.filter { it.t in (preTotal + lossAt - 90)..(preTotal + lossAt + 90) }
                losses += Loss("micro", "Microcorte de 2 s", "Se pierde el enlace 2 s a mitad del intradós de la pala B y vuelve antes de que el dron actúe.",
                    listOf(preTotal + lossAt to "Enlace perdido: el dron sigue la misión (la acción por pérdida espera %.0f s)".format(failsafeDelayS),
                        preTotal + lossAt to "Mientras dura el corte el piloto no ve vídeo y la vigilancia de proximidad de la app no puede pausar; el freno de la evasión del dron sigue activo",
                        preTotal + lossAt + 2 to "Enlace recuperado: la misión continúa sin cambios"),
                    window, "Sin efecto en el vuelo", base.minDistance, base.minDistanceComponent, Double.NaN, 0.0, idealTotal, 0)
            }
            // 2) Pérdida con reconexión a los 25 s (durante la vuelta a casa) y 3) sin reconexión, delante y detrás del rotor.
            for ((id, idx, reconnect) in listOf(Triple("reconnect", front, true), Triple("noRecFront", front, false), Triple("noRecBehind", behind, false))) {
                val part = partial(idx)
                val (tel, bat) = missionTel(part, p.waypoints, dc, preTotal, bat0, 2.0)
                val lossT = preTotal + part.flightTimeSec
                val last = part.samples.last()
                val sim = LinkLossSimulator(t, wm, home, LinkLossConfig(immediateRth = true, rthAltitudeM = p.schedule.heightAt(idx).toDouble()), dr)
                val r = sim.run(last.pos, lossT + failsafeDelayS, bat - dr(9.0) * failsafeDelayS)
                val events = ArrayList<Pair<Double, String>>()
                events += lossT to "Waypoint %d de %d: se pierde el enlace; el dron sigue la misión %.0f s".format(idx + 1, p.waypoints.size, failsafeDelayS)
                events += r.events.filterNot { it.second.startsWith("Aterrizado") }.mapIndexed { i, e -> if (i == 0) e.first to "Sin enlace %.0f s: el dron sale de la misión y vuelve a casa (KMZ goBack) con la altura de RTH de este tramo: %d m".format(failsafeDelayS, p.schedule.heightAt(idx)) else e }
                if (reconnect) {
                    val at = lossT + reconnectAfterS
                    val st = stateNames[r.samples.firstOrNull { it.t >= at }?.state?.name ?: "LANDED"]
                    events += at to "Enlace recuperado (%.0f s después) con el dron en %s: sigue volviendo a casa. El piloto puede detenerlo con el paro de emergencia y volar a mano, pero la misión ya no se puede reanudar".format(reconnectAfterS, st)
                }
                events.sortBy { it.first }
                val landT = r.endTime
                // Reinicio: la app no reanuda. Al aterrizar se cambia la batería y se repite todo (foto ID, mediciones, plan y misión).
                events += landT to "Aterrizado ${r.events.lastOrNull { it.second.startsWith("Aterrizado") }?.second?.removePrefix("Aterrizado ") ?: ""} (batería %.0f %%). La app reinicia la inspección desde la foto ID: cambio de batería y repetición completa".format(r.endBattery)
                val jobTotal = landT + batterySwapS + idealTotal
                val name = when (id) {
                    "reconnect" -> "Pérdida y reconexión a los 25 s"
                    "noRecFront" -> "Sin reconexión, delante del rotor"
                    else -> "Sin reconexión, detrás del rotor"
                }
                val desc = when (id) {
                    "reconnect" -> "Se pierde el enlace a mitad del intradós de la pala B y vuelve 25 s después, con el dron ya volviendo a casa."
                    "noRecFront" -> "Se pierde el enlace a mitad del intradós de la pala B y no vuelve."
                    else -> "Se pierde el enlace en el punto de la pala A (12 h) más alejado detrás del rotor y no vuelve."
                }
                losses += Loss(id, name, desc, events, tel + lossTel(r, wm, 2.0), r.outcome, min(part.minDistance, r.minDistance),
                    if (part.minDistance <= r.minDistance) part.minDistanceComponent else r.minComponent, r.endBattery, landT, jobTotal, part.photos.size)
            }
            // 4) Sin reconexión durante la medición (vuelo manual, antes del plan): RTH a la altura actual (20 m mínimo).
            run {
                val k = measureOrder.indexOf(TurbineMeasurementLocation.TIP_12)
                val start = p.measurePos[k]
                val t0 = pre[0].second + pre[1].second + (0..k).sumOf { i -> (p.measurePos[i] - p.measurePos[max(0, i - 1)]).norm / manualSpeed + aimS } + p.measureS.take(k).sum()
                val bat = 100.0 - dr(9.0) * t0
                val r = LinkLossSimulator(t, wm, home, LinkLossConfig(immediateRth = true, rthAltitudeM = ReturnHomeSafety.DJI_MIN_RTH_HEIGHT_M.toDouble()), dr)
                    .run(start, t0 + failsafeDelayS, bat - dr(9.0) * failsafeDelayS)
                val events = ArrayList<Pair<Double, String>>()
                events += t0 to "Midiendo la punta de la pala de las 12 h (vuelo manual, 5 m delante): se pierde el enlace"
                events += r.events.filterNot { it.second.startsWith("Aterrizado") }.mapIndexed { i, e -> if (i == 0) e.first to "Sin enlace %.0f s: vuelve a casa; va más alto que la altura de RTH (20 m), así que vuelve en línea recta a su altura y baja".format(failsafeDelayS) else e }
                events += r.endTime to "Aterrizado ${r.events.lastOrNull { it.second.startsWith("Aterrizado") }?.second?.removePrefix("Aterrizado ") ?: ""}. Las mediciones se pierden: al volver a despegar se mide de nuevo"
                losses += Loss("noRecMeasure", "Sin reconexión durante la medición", "Se pierde el enlace midiendo la punta de la pala de las 12 h, antes de tener plan.",
                    events, lossTel(r, wm, 2.0), r.outcome, r.minDistance, r.minComponent, r.endBattery, r.endTime, r.endTime + batterySwapS + idealTotal, 0)
            }
            sb.append("\"losses\":[${losses.joinToString(",") { l ->
                "{\"id\":${q(l.id)},\"name\":${q(l.name)},\"desc\":${q(l.desc)},\"outcome\":${q(l.outcome)},\"minD\":${n(l.minD)},\"minC\":${q(l.minC)}," +
                    "\"landBat\":${n(l.landBat, 1)},\"lostS\":${n(l.lostS, 0)},\"jobTotal\":${n(l.jobTotal, 0)},\"photosLost\":${l.photosLost}," +
                    "\"events\":[${l.events.joinToString(",") { "[${n(it.first, 0)},${q(it.second)}]" }}],\"tel\":${telJson(l.tel, segNames)}}"
            }}],\"idealTotal\":${n(idealTotal, 0)}}")
            losses.forEach { console += "%-4s %-7s %-12s %s dmin=%5.2f m (%s) aterriza=%4.0f s trabajo total=%5.0f s".format(tc.id, dc.id, it.id, it.outcome, it.minD, it.minC, it.lostS, it.jobTotal) }
        }
        sb.append("]}")
        val out = File("build/sim-output/onestop-study.json")
        out.parentFile.mkdirs()
        out.writeText(sb.toString())
        println("== Estudio One Stop (${out.length() / 1024} KB)")
        console.forEach { println(it) }
        File("build/sim-output/onestop-study-summary.txt").writeText(console.joinToString("\n"))
        val template = OneStopStudyTest::class.java.getResourceAsStream("/sim/study_template.html")?.bufferedReader(Charsets.UTF_8)?.readText()
            ?: error("falta el recurso /sim/study_template.html")
        File("build/sim-output/onestop-study.html").writeText(template.replace("/*DATA*/null/*END*/", sb.toString().replace("</", "<\\/")), Charsets.UTF_8)
        assertTrue(out.length() > 0)
    }
}
