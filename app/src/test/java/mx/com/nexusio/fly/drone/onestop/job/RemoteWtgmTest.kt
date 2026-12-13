package mx.com.nexusio.fly.drone.onestop.job

import mx.com.nexusio.fly.drone.onestop.wtgmfile.WtgmReader
import mx.com.nexusio.fly.drone.onestop.wtgmfile.toTurbineJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RemoteWtgmTest {
    private val list = """
        [{"id":"a","wind_farm":"Bii Stinu","manufacturer":"Siemens Gamesa","wtg_model":"G80","tower_height_m":"78","rotor_diameter_m":"80","blade_length_m":"40","created_at":"2026-10-25 17:18:33.342859+00"},
         {"id":"b","wind_farm":"El Cortijo","manufacturer":"Nordex Windpower","wtg_model":"AW-125/3000","tower_height_m":120,"rotor_diameter_m":125,"blade_length_m":62.5,"created_at":"2026-10-24 20:16:26+00"},
         {"id":"c","wind_farm":"Santo Domingo","manufacturer":null,"wtg_model":"G80","tower_height_m":null,"rotor_diameter_m":null,"blade_length_m":null,"created_at":"2026-10-24 21:12:43+00"}]
    """.trimIndent()

    @Test fun `lee la lista con numeros como texto, numeros y nulos`() {
        val rows = RemoteWtgmParser.parseList(list)
        assertEquals(3, rows.size)
        assertEquals(78.0, rows[0].towerHeightM!!, 0.0)
        assertEquals(62.5, rows[1].bladeLengthM!!, 0.0)
        assertNull(rows[2].towerHeightM)
        assertEquals("", rows[2].manufacturer)
        assertEquals("25/10/2026", rows[0].createdDay)
    }

    @Test fun `el parque del proyecto va primero aunque cambien acentos y mayusculas`() {
        val rows = RemoteWtgmParser.parseList(list)
        assertEquals(listOf("b", "a", "c"), RemoteWtgmParser.sorted(rows, "  el CORTIJO ").map { it.id })
        assertEquals(listOf("a", "c", "b"), RemoteWtgmParser.sorted(rows, null).map { it.id })
        assertTrue(RemoteWtgmParser.sameFarm("Eólica del sur", "eolica DEL sur"))
        assertFalse(RemoteWtgmParser.sameFarm("", ""))
    }

    @Test fun `una respuesta que no es lista se rechaza`() {
        try { RemoteWtgmParser.parseList("{\"message\":\"error\"}"); fail() } catch (e: RemoteWtgmException) { }
    }

    @Test fun `el wtgm bajado de la base pasa el lector con su checksum`() {
        val stored = javaClass.getResource("/wtgm/db_El_Cortijo.wtgm")!!.readText().trim()
        val file = WtgmReader.parse(stored)
        assertEquals("AW-125/3000", file.turbine.type)
        assertEquals(120.0, file.turbine.towerHeight!!, 0.0)
        assertEquals(62.5, file.turbine.bladeLength!!, 0.0)
        assertEquals(11, file.toTurbineJob().dimensions.size)
    }

    @Test fun `la lista de app_project_wtgm acepta created_at nulo`() {
        val rows = RemoteWtgmParser.parseList(
            """[{"id":"x","wind_farm":"Bii Stinu","manufacturer":null,"wtg_model":"G80","tower_height_m":78,"rotor_diameter_m":80,"blade_length_m":40,"created_at":null}]"""
        )
        assertEquals(1, rows.size)
        assertNull(rows[0].createdAt)
        assertEquals("", rows[0].createdDay)
    }

    private fun row(id: String, model: String = "G80", tower: Double? = 78.0, farm: String = "Bii Stinu") =
        RemoteWtgm(id, farm, "Siemens Gamesa", model, tower, 80.0, 40.0, "2026-10-25T17:18:33+00:00")

    @Test fun `60 renglones iguales dan un grupo con 60`() {
        val groups = RemoteWtgmParser.grouped((1..60).map { row("t$it") })
        assertEquals(1, groups.size)
        assertEquals(60, groups[0].second)
        assertEquals("t1", groups[0].first.id)
    }

    @Test fun `dos modelos dan dos grupos en el orden de la lista`() {
        val groups = RemoteWtgmParser.grouped(listOf(row("a"), row("b", model = "G114"), row("c")))
        assertEquals(listOf("a" to 2, "b" to 1), groups.map { it.first.id to it.second })
    }

    @Test fun `mismo modelo con distinta altura de buje dan dos grupos`() {
        val groups = RemoteWtgmParser.grouped(listOf(row("a", tower = 78.0), row("b", tower = 90.0)))
        assertEquals(2, groups.size)
    }
}
