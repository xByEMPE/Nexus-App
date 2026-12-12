package mx.com.nexusio.fly.license

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException

class KeyRecoveryTest {

    @Test
    fun isKeyError_recognisesKeyFailuresAndCauses() {
        assertTrue(KeyRecovery.isKeyError(InvalidKeyException()))
        assertTrue(KeyRecovery.isKeyError(KeyStoreException()))
        assertTrue(KeyRecovery.isKeyError(UnrecoverableKeyException()))
        assertTrue(KeyRecovery.isKeyError(RuntimeException(InvalidKeyException())))
        assertFalse(KeyRecovery.isKeyError(IOException()))
        assertFalse(KeyRecovery.isKeyError(IllegalStateException()))
    }

    @Test
    fun keyError_resetsAndRetriesOnce() {
        var resets = 0
        var attempts = 0
        val r = KeyRecovery.retryOnce(resetKey = { resets++ }) {
            attempts++
            if (attempts == 1) throw InvalidKeyException("blob inválido")
            "ok"
        }
        assertEquals("ok", r)
        assertEquals(1, resets)
        assertEquals(2, attempts)
    }

    @Test
    fun persistentKeyError_retriesOnlyOnceThenThrows() {
        var resets = 0
        var attempts = 0
        try {
            KeyRecovery.retryOnce(resetKey = { resets++ }) {
                attempts++
                throw KeyStoreException("roto")
            }
            fail("debió lanzar")
        } catch (e: KeyStoreException) {
            assertEquals(1, resets)
            assertEquals(2, attempts)
        }
    }

    @Test
    fun otherError_isRethrownWithoutReset() {
        var resets = 0
        val io = IOException("disco lleno")
        try {
            KeyRecovery.retryOnce(resetKey = { resets++ }) { throw io }
            fail("debió lanzar")
        } catch (e: IOException) {
            assertSame(io, e)
            assertEquals(0, resets)
        }
    }
}
