package mx.com.nexusio.fly.license

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Estado de licencias de la instalación:
 * `{ "install_id": uuid, "ledgers": { "<projectId>": LicenseLedger.toJson() }, "refusals": { "<projectId>": código } }`.
 */
interface LicenseStorage {
    /** `null` si no hay estado o no se puede leer. */
    fun load(): JSONObject?

    /** Puede lanzar si no se pudo escribir. */
    fun save(state: JSONObject)
}

/**
 * Guarda el estado cifrado con AES-256-GCM y una llave del Android Keystore (no sale del dispositivo).
 * Archivo `filesDir/license.bin` = [IV de 12 bytes][cifrado + etiqueta]. Si el archivo no se puede descifrar
 * (llave borrada, archivo alterado o copiado de otro teléfono), [load] da `null` y se empieza de cero con un
 * `install_id` nuevo: a propósito, la bitácora no se puede falsificar ni trasplantar.
 */
class KeystoreLicenseStorage(ctx: Context) : LicenseStorage {

    private val file = File(ctx.filesDir, FILE_NAME)
    private val tmp = File(ctx.filesDir, "$FILE_NAME.tmp")

    override fun load(): JSONObject? = try {
        if (!file.exists()) {
            null
        } else {
            val bytes = file.readBytes()
            val key = existingKey()
            if (key == null || bytes.size <= IV_BYTES) {
                null
            } else {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
                JSONObject(String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8))
            }
        }
    } catch (e: Exception) {
        null
    }

    override fun save(state: JSONObject) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
        val iv = cipher.iv
        if (iv == null || iv.size != IV_BYTES) throw IOException("IV inesperado")
        val sealed = cipher.doFinal(state.toString().toByteArray(Charsets.UTF_8))
        FileOutputStream(tmp).use { out ->
            out.write(iv)
            out.write(sealed)
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("No se pudo reemplazar $FILE_NAME")
        }
    }

    private fun existingKey(): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return ks.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun createKey(): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "nexus_license_v1"
        const val FILE_NAME = "license.bin"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
