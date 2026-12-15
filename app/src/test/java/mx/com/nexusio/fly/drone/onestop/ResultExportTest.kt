package mx.com.nexusio.fly.drone.onestop

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResultExportTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun idPhotoHeader_hasNameFolderNumberAndTime() {
        val h = ResultExport.idPhotoHeader("DJI_20261215100000_0001", 100, 1, "2026-12-15T16:00:00Z")
        assertNotNull(h)
        assertEquals("DJI_20261215100000_0001", h!!.getString("expectedFileName"))
        assertEquals(100, h.getInt("dirNo"))
        assertEquals(1, h.getInt("fileNo"))
        assertEquals("2026-12-15T16:00:00Z", h.getString("time"))
    }

    @Test
    fun idPhotoHeader_isNullWithoutFileName() {
        assertNull(ResultExport.idPhotoHeader(null, 100, 1, "2026-12-15T16:00:00Z"))
        assertNull(ResultExport.idPhotoHeader("", 100, 1, "2026-12-15T16:00:00Z"))
    }

    @Test
    fun copyToVisibleFolder_createsNexusInspeccionesAndCopiesBytes() {
        val docs = tmp.newFolder("Documents")
        val src = tmp.newFile("WTG-01_20261215160000.json").apply { writeText("{\"a\":1}") }
        val out = ResultExport.copyToVisibleFolder(src, docs)
        assertNotNull(out)
        assertEquals(docs.resolve("Nexus").resolve("inspecciones").resolve(src.name), out)
        assertTrue(out!!.isFile)
        assertEquals("{\"a\":1}", out.readText())
        assertEquals(1, JSONObject(out.readText()).getInt("a"))
    }

    @Test
    fun copyToVisibleFolder_overwritesPreviousCopy() {
        val docs = tmp.newFolder("Documents")
        val src = tmp.newFile("r.json").apply { writeText("viejo") }
        ResultExport.copyToVisibleFolder(src, docs)
        src.writeText("nuevo y más largo")
        val out = ResultExport.copyToVisibleFolder(src, docs)
        assertEquals("nuevo y más largo", out!!.readText())
        assertEquals(1, out.parentFile!!.listFiles()!!.size)
    }

    @Test
    fun copyToVisibleFolder_returnsNullWhenFolderCannotBeCreated() {
        val notADir = tmp.newFile("Documents")
        val src = tmp.newFile("r.json").apply { writeText("x") }
        assertNull(ResultExport.copyToVisibleFolder(src, notADir))
    }
}
