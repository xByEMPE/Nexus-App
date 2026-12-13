package mx.com.nexusio.fly.ui

import mx.com.nexusio.fly.drone.onestop.job.RemoteWtgmParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppApiTest {
    @Test fun `isClientPilot es true solo si el proyecto lo marca`() {
        assertTrue(AppApi.isClientPilot(JSONObject("""{"is_client_pilot":true}""")))
        assertFalse(AppApi.isClientPilot(JSONObject("""{"is_client_pilot":false}""")))
        assertFalse(AppApi.isClientPilot(JSONObject("{}")))
    }

    @Test fun `licensePackage lee el paquete de la licencia del proyecto`() {
        assertEquals("a_three_stop", AppApi.licensePackage(JSONObject("""{"license":{"package":"a_three_stop","status":"active"}}""")))
        assertEquals("a_one_stop", AppApi.licensePackage(JSONObject("""{"license":{"package":"a_one_stop","status":"suspended"}}""")))
    }

    @Test fun `licensePackage sin licencia, terminada o de un servidor viejo da null`() {
        assertNull(AppApi.licensePackage(JSONObject("{}")))
        assertNull(AppApi.licensePackage(JSONObject("""{"license":null}""")))
        assertNull(AppApi.licensePackage(JSONObject("""{"license":{"package":"a_three_stop","status":"finished"}}""")))
        assertNull(AppApi.licensePackage(JSONObject("""{"license":{"package":null,"status":"active"}}""")))
        assertNull(AppApi.licensePackage(JSONObject("""{"license":{"package":"","status":"active"}}""")))
    }

    @Test fun `turbinesFromRpc separa turbinas e inspecciones`() {
        val json = JSONObject(
            """{"turbines":[{"id":"t1","name":"A-01","wind_turbine_specs":{"blade_length_m":40}}],
                "inspections":[{"asset_id":"t1","status":"pending","inspected_at":null,"blade_length_m":null},
                               {"asset_id":"t2","status":"done","inspected_at":"2026-01-01","blade_length_m":41.5}]}"""
        )
        val (turbines, inspections) = AppApi.turbinesFromRpc(json)
        assertEquals(1, turbines.length())
        assertEquals("A-01", turbines.getJSONObject(0).getString("name"))
        assertEquals(2, inspections.length())
        assertEquals("t2", inspections.getJSONObject(1).getString("asset_id"))
    }

    @Test fun `turbinesFromRpc sin claves da listas vacias`() {
        val (turbines, inspections) = AppApi.turbinesFromRpc(JSONObject("{}"))
        assertEquals(0, turbines.length())
        assertEquals(0, inspections.length())
    }

    @Test fun `la lista de app_project_wtgm con created_at nulo se lee`() {
        val rows = RemoteWtgmParser.parseList(
            """[{"id":"x","wind_farm":"Bii Stinu","manufacturer":"Nordex","wtg_model":"N117","tower_height_m":91,"rotor_diameter_m":117,"blade_length_m":57.5,"created_at":null}]"""
        )
        assertEquals(1, rows.size)
        assertNull(rows[0].createdAt)
        assertEquals("", rows[0].createdDay)
        assertEquals(57.5, rows[0].bladeLengthM!!, 0.0)
    }

    @Test fun `un cache sin is_client_pilot no sirve y uno con el campo si`() {
        assertFalse(AppApi.cacheHasRoleInfo(org.json.JSONArray("""[{"id":"p1","name":"A"}]""")))
        assertFalse(AppApi.cacheHasRoleInfo(org.json.JSONArray("""[{"id":"p1","is_client_pilot":false},{"id":"p2"}]""")))
        assertTrue(AppApi.cacheHasRoleInfo(org.json.JSONArray("""[{"id":"p1","is_client_pilot":false},{"id":"p2","is_client_pilot":true}]""")))
        assertTrue(AppApi.cacheHasRoleInfo(org.json.JSONArray("[]")))
    }

    @Test fun `presenceBody recorta versión a 40 y dispositivo a 80`() {
        val body = AppApi.presenceBody(5, "4.1", "Google Pixel 7")
        assertEquals(5, body.getInt("p_version_code"))
        assertEquals("4.1", body.getString("p_version_name"))
        assertEquals("Google Pixel 7", body.getString("p_device_model"))

        val long = AppApi.presenceBody(5, "v".repeat(50), "d".repeat(100))
        assertEquals(40, long.getString("p_version_name").length)
        assertEquals(80, long.getString("p_device_model").length)
    }
}
