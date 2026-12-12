package mx.com.nexusio.fly.license

import org.json.JSONObject

/**
 * Lote de permisos tal como lo firma la Edge Function `license-lease`.
 * [payload] es el JSON en UTF-8 codificado en base64url sin relleno; [sig] es Ed25519 sobre esos bytes.
 */
data class SignedLease(val kid: String, val payload: String, val sig: String) {

    fun toJson(): JSONObject = JSONObject()
        .put("kid", kid)
        .put("payload", payload)
        .put("sig", sig)

    companion object {
        /** `null` si falta un campo o no es texto. */
        fun fromJson(o: JSONObject?): SignedLease? {
            if (o == null) return null
            val kid = o.opt("kid") as? String ?: return null
            val payload = o.opt("payload") as? String ?: return null
            val sig = o.opt("sig") as? String ?: return null
            return SignedLease(kid, payload, sig)
        }
    }
}
