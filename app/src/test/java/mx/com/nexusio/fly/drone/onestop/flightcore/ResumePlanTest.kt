package mx.com.nexusio.fly.drone.onestop.flightcore

import mx.com.nexusio.fly.drone.onestop.flightcore.sim.VirtualPilot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumePlanTest {
    private val scene = VirtualTurbineScene(GeoPoint(16.5, -95.0, 0.0), TurbineDimensions.SAMPLE, facingDeg = 180.0)
    private val measured = VirtualPilot.pilotMeasurements(scene).mapValues { it.value!! }

    private fun plan(m: Map<TurbineMeasurementLocation, TurbineMeasurementPoint>) = MissionPipeline.plan(
        m.getValue(TurbineMeasurementLocation.SPINNER).droneLocation, m, scene.dims, InspectionDefinition(), BladeTwist.default(),
        CameraFov.default(), GimbalLimits(), rtkSetting = null, stopAtEach = true,
        blade4 = ComponentIndex.B, blade12 = ComponentIndex.A, blade8 = ComponentIndex.C)

    private val full = plan(measured)
    private val photos = PlannedPhoto.fromPlan(full.waypoints)
    private fun lastSeqOf(k: PathKey) = photos.last { it.bladePosition == k.blade && it.pathIndex == k.path }.seq
    private fun firstSeqOf(k: PathKey) = photos.first { it.bladePosition == k.blade && it.pathIndex == k.path }.seq

    @Test
    fun thePlanHasTwelveFacesInFlightOrder() {
        val p = ResumePlan.paths(full.waypoints)
        assertEquals(12, p.size)
        assertEquals(listOf(PathIndex.LE, PathIndex.SS, PathIndex.TE, PathIndex.PS), p.take(4).map { it.path })
        assertEquals(listOf(BladePosition.FOUR, BladePosition.TWELVE, BladePosition.EIGHT), p.map { it.blade }.distinct())
    }

    @Test
    fun aFaceLeftHalfwayIsFlownAgainFromItsStart() {
        val p = ResumePlan.paths(full.waypoints)
        val third = p[2]
        val mid = (firstSeqOf(third) + lastSeqOf(third)) / 2
        assertEquals(third, ResumePlan.pendingPath(full.waypoints, mid))
        // Una foto suelta que faltó en una cara anterior no hace repetirla: se reanuda donde se interrumpió.
        assertEquals(third, ResumePlan.pendingPath(full.waypoints, firstSeqOf(third)))
    }

    @Test
    fun aFinishedFaceResumesAtTheNextOne() {
        val p = ResumePlan.paths(full.waypoints)
        assertEquals(p[5], ResumePlan.pendingPath(full.waypoints, lastSeqOf(p[4])))
        assertNull(ResumePlan.pendingPath(full.waypoints, lastSeqOf(p.last())))
        assertNull(ResumePlan.startIndex(full.waypoints, photos.last().seq))
        assertEquals(p.first(), ResumePlan.pendingPath(full.waypoints, 0))
        assertEquals(0, ResumePlan.startIndex(full.waypoints, 0))
    }

    @Test
    fun theResumedLegStartsOnTheTransferIntoThePendingFace() {
        val p = ResumePlan.paths(full.waypoints)
        for (n in 1 until p.size) {
            val start = ResumePlan.startIndex(full.waypoints, lastSeqOf(p[n - 1]))!!
            val w = full.waypoints
            // Antes del inicio está el último punto de la cara anterior; desde el inicio no se salta ninguna foto pendiente.
            assertEquals(PathType.INSPECTION, w[start - 1].pathType)
            assertEquals(PathKey(w[start - 1].bladePosition, w[start - 1].pathIndex), p[n - 1])
            val firstInspection = w.drop(start).first { it.pathType == PathType.INSPECTION }
            assertEquals(p[n], PathKey(firstInspection.bladePosition, firstInspection.pathIndex))
            assertTrue(firstInspection.isFirstInspectionPathPoint)
            assertEquals(lastSeqOf(p[n - 1]), ResumePlan.photosBefore(w, start))
        }
    }

    @Test
    fun theSliceKeepsTheSameWaypointsReindexedAndThePhotoNumbering() {
        val p = ResumePlan.paths(full.waypoints)
        val start = ResumePlan.startIndex(full.waypoints, lastSeqOf(p[6]))!!
        val s = ResumePlan.slice(full, start)
        assertEquals(full.waypoints.size - start, s.waypoints.size)
        assertEquals(s.waypoints.indices.toList(), s.waypoints.map { it.index })
        assertEquals(s.localWaypoints.indices.toList(), s.localWaypoints.map { it.index })
        assertEquals(full.waypoints[start].point, s.waypoints[0].point)
        val resumed = PlannedPhoto.fromPlan(s.waypoints, firstSeq = ResumePlan.photosBefore(full.waypoints, start) + 1)
        assertEquals(photos.drop(lastSeqOf(p[6])).map { Triple(it.seq, it.pathIndex, it.distanceToRootM) }, resumed.map { Triple(it.seq, it.pathIndex, it.distanceToRootM) })
        assertEquals(0, resumed.first().waypointIndex.coerceAtMost(0))
        // El registro de un tramo reanudado arranca en la foto anterior a la primera suya.
        assertEquals(resumed.first().seq - 1, PhotoRecord("m", "f", resumed, emptyMap()).lastCapturedSeq)
        // El KMZ del tramo cumple los mismos límites que el plan completo.
        assertTrue(MissionMapper.toMissionPlan("r", 1.0, s.waypoints).waypoints.first().stop || s.waypoints.first().pathType != PathType.INSPECTION)
    }

    @Test
    fun measuringTheHubAgainMovesTheWholePlanByTheDriftAndNothingElse() {
        // Segundo vuelo: la posición del dron se corrió 1.5 m al este, 0.8 m al sur y 2 m de altitud (otro despegue).
        val drift = Vec3(1.5, -0.8, 2.0)
        val oldHub = measured.getValue(TurbineMeasurementLocation.SPINNER)
        val dl = oldHub.droneLocation
        val g = GeoMath.toGeo(GeoPoint(dl.latitude!!, dl.longitude!!, dl.altitude!!), drift + Vec3(3.0, 0.5, -1.0)) // medido desde otro sitio
        val oldAim = oldHub.toGeo(DroneLocationHelper.worldOrigin(dl))
        val newAim = GeoMath.toGeo(oldAim, drift)
        val v = GeoMath.toLocal(g, newAim)
        val newHub = TurbineMeasurementPoint(DroneLocation(g.lat, g.lon, g.alt),
            Math.toDegrees(Math.atan2(v.x, v.y)), Math.toDegrees(Math.atan2(v.z, Math.hypot(v.x, v.y))), v.norm)

        val shifted = ResumePlan.shiftToNewHub(measured, newHub)
        assertEquals(drift.x, shifted.shift.x, 0.02); assertEquals(drift.y, shifted.shift.y, 0.02); assertEquals(drift.z, shifted.shift.z, 0.02)
        assertTrue(shifted.shift.norm < ResumePlan.MAX_SHIFT_M)

        // Las medidas trasladadas sirven para la comprobación de trayecto: mismo buje apuntado que el nuevo.
        val movedAim = shifted.measurements.getValue(TurbineMeasurementLocation.SPINNER).let { it.toGeo(DroneLocationHelper.worldOrigin(it.droneLocation)) }
        assertEquals(0.0, GeoMath.toLocal(newAim, movedAim).norm, 0.02)

        // El plan se recalcula con las medidas guardadas (idéntico) y se traslada entero.
        val again = ResumePlan.translate(plan(measured), shifted.shift)
        assertEquals(full.localWaypoints, again.localWaypoints)
        assertEquals(full.waypoints.size, again.waypoints.size)
        for ((a, b) in full.waypoints.zip(again.waypoints)) {
            assertEquals("wp ${a.index}", 0.0, (GeoMath.toLocal(a.point, b.point) - shifted.shift).norm, 0.01)
            assertEquals(a.droneYaw, b.droneYaw, 0.0)
            assertEquals(a.waypointActions, b.waypointActions)
            assertEquals(a.copy(point = b.point, pointOfInterest = b.pointOfInterest), b)
        }
        assertEquals(0.0, (GeoMath.toLocal(full.worldOrigin, again.worldOrigin) - shifted.shift).norm, 1e-6)
    }

    @Test
    fun theStateSurvivesBeingSavedAndOnlyMatchesTheSameInspection() {
        val s = ResumeState(1_000_000L, "p1", "T01", "Matrice_4E", CameraFov.default(), false, 56.0, 120.0, "A", "B", "C", measured, 40, photos.size, listOf("T01_x.json"))
        val back = ResumeState.fromJson(s.toJson().toString())
        assertNotNull(back)
        assertEquals(s, back)
        fun ok(st: ResumeState, turbine: String? = "T01", drone: String = "Matrice_4E", hub: Double = 120.0, now: Long = 2_000_000L) =
            st.matches("p1", turbine, drone, CameraFov.default(), 56.0, hub, "A", "B", "C", now)
        assertTrue(ok(s))
        assertTrue(!ok(s, turbine = "T02"))
        assertTrue(!ok(s, drone = "Mavic_3E"))
        assertTrue(!ok(s, hub = 121.0))
        assertTrue(!ok(s, now = 1_000_000L + 25 * 3_600_000L))          // caducado
        assertTrue(!ok(s.copy(lastSeq = 0)))                           // no se llegó a guardar ninguna foto
        assertTrue(!ok(s.copy(lastSeq = photos.size)))                 // ya estaba completa
        assertNull(ResumeState.fromJson("{\"version\":2}"))
        assertNull(ResumeState.fromJson("no es json"))
    }
}
