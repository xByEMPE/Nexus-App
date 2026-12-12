package mx.com.nexusio.fly.license

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Verifica la firma Ed25519 de un lote, igual que `verifyLease` de la Edge Function:
 * se firman los bytes UTF-8 del JSON tal como viajan (base64url sin relleno), sin canonizar.
 */
object LeaseVerifier {

    private const val KEY_BYTES = 32
    private const val SIG_BYTES = 64

    /** El contenido del lote, o `null` si la llave, la firma, el base64url o el JSON no sirven. Nunca lanza. */
    fun verify(lease: SignedLease, publicKeyB64Url: String): LeasePayload? = try {
        val key = decodeB64Url(publicKeyB64Url.trim())?.takeIf { it.size == KEY_BYTES }
        val bytes = decodeB64Url(lease.payload)
        val sig = decodeB64Url(lease.sig)?.takeIf { it.size == SIG_BYTES }
        if (key == null || bytes == null || sig == null) {
            null
        } else {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(key, 0))
            signer.update(bytes, 0, bytes.size)
            if (!signer.verifySignature(sig)) null else utf8(bytes)?.let { LeasePayload.parse(it) }
        }
    } catch (e: Exception) {
        null
    }

    /** UTF-8 estricto, como el `TextDecoder(fatal)` del servidor. */
    private fun utf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: Exception) {
        null
    }

    /**
     * base64url sin relleno (RFC 4648 §5). `null` si hay un carácter fuera de `A-Za-z0-9-_`, relleno, una
     * longitud imposible o bits sobrantes distintos de cero (así cada byte tiene una sola escritura).
     * Escrito a mano porque `java.util.Base64` pide API 26 y `android.util.Base64` no existe en pruebas JVM.
     */
    internal fun decodeB64Url(s: String): ByteArray? {
        if (s.isEmpty() || s.length % 4 == 1) return null
        val out = ByteArray(s.length * 6 / 8)
        var acc = 0
        var bits = 0
        var n = 0
        for (c in s) {
            val v = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '-' -> 62
                '_' -> 63
                else -> return null
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[n++] = (acc shr bits).toByte()
                acc = acc and ((1 shl bits) - 1)
            }
        }
        if (acc != 0) return null
        return out
    }
}
