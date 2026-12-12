package mx.com.nexusio.fly.ui

import org.json.JSONArray
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManagerTest {

    private fun releases(json: String) = JSONArray(json)

    @Test
    fun newerNonMandatoryIsNotRequired() {
        assertFalse(UpdateManager.requiresMandatoryUpdate(4, releases("""[{"version_code":5,"mandatory":false}]""")))
    }

    @Test
    fun newerMandatoryIsRequired() {
        assertTrue(UpdateManager.requiresMandatoryUpdate(4, releases("""[{"version_code":5,"mandatory":true}]""")))
    }

    @Test
    fun sameVersionMandatoryIsNotRequired() {
        assertFalse(UpdateManager.requiresMandatoryUpdate(4, releases("""[{"version_code":4,"mandatory":true}]""")))
    }

    @Test
    fun missingOrNonBooleanFieldIsNotRequired() {
        assertFalse(UpdateManager.requiresMandatoryUpdate(4, releases("""[{"version_code":5}]""")))
        assertFalse(UpdateManager.requiresMandatoryUpdate(4, releases("""[{"version_code":5,"mandatory":"true"}]""")))
        assertFalse(UpdateManager.requiresMandatoryUpdate(4, releases("""[{"version_code":5,"mandatory":null}]""")))
    }

    @Test
    fun anyNewerMandatoryReleaseCounts() {
        assertTrue(UpdateManager.requiresMandatoryUpdate(4, releases(
            """[{"version_code":6,"mandatory":false},{"version_code":5,"mandatory":true},{"version_code":3,"mandatory":true}]""")))
    }
}
