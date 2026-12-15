package mx.com.nexusio.fly.drone.onestop

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File

/**
 * Lo que el importador de escritorio necesita del resultado: qué archivo de la tarjeta es la foto de ID y una copia
 * del JSON en una carpeta visible por USB (`Documents/Nexus/inspecciones`).
 */
object ResultExport {
    private const val SUBFOLDER = "Nexus/inspecciones"

    /** Tiempo tras el disparo de la foto de ID en que un JPEG del dron se acepta como esa foto. */
    const val ID_PHOTO_WINDOW_MS = 30_000L

    /** Un JPEG es la foto de ID solo si llega dentro de la ventana posterior al disparo (armedAtMs = null: no hay disparo). */
    fun acceptsAsIdPhoto(armedAtMs: Long?, nowMs: Long, windowMs: Long = ID_PHOTO_WINDOW_MS): Boolean =
        armedAtMs != null && nowMs - armedAtMs in 0..windowMs

    private val mediaUris = java.util.concurrent.ConcurrentHashMap<String, android.net.Uri>()

    /** Cabecera `idPhoto` del JSON, o null si no se conoce el archivo. */
    fun idPhotoHeader(expectedFileName: String?, dirNo: Int?, fileNo: Int?, timeIso: String?): JSONObject? {
        if (expectedFileName.isNullOrBlank()) return null
        return JSONObject().apply {
            put("expectedFileName", expectedFileName)
            put("dirNo", dirNo ?: JSONObject.NULL)
            put("fileNo", fileNo ?: JSONObject.NULL)
            put("time", timeIso ?: JSONObject.NULL)
        }
    }

    /** Copia `source` a `<docs>/Nexus/inspecciones/<nombre>`; devuelve el destino o null si falla (nunca lanza). */
    fun copyToVisibleFolder(source: File, docsDir: File): File? = try {
        val dir = File(docsDir, SUBFOLDER)
        if (!dir.isDirectory && !dir.mkdirs()) null
        else File(dir, source.name).also { source.copyTo(it, overwrite = true) }
    } catch (_: Throwable) {
        null
    }

    /** Igual que [copyToVisibleFolder] pero con el contenido ya serializado (no relee el archivo privado). */
    fun copyContentToVisibleFolder(name: String, content: ByteArray, docsDir: File): File? = try {
        val dir = File(docsDir, SUBFOLDER)
        if (!dir.isDirectory && !dir.mkdirs()) null
        else File(dir, name).also { it.writeBytes(content) }
    } catch (_: Throwable) {
        null
    }

    /**
     * Con Android 10+ y targetSdk 30 el acceso directo a `Documents` ya no está permitido (almacenamiento con ámbito),
     * así que se escribe con MediaStore en `Documents/Nexus/inspecciones`. El Uri del primer insert se recuerda por
     * nombre y se reutiliza. Devuelve true si la copia quedó hecha; nunca lanza.
     */
    fun copyWithMediaStore(context: Context, name: String, content: ByteArray): Boolean = try {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri("external")
        fun write(uri: android.net.Uri): Boolean =
            resolver.openOutputStream(uri, "wt")?.use { it.write(content); true } ?: false
        val cached = mediaUris[name]
        if (cached != null && runCatching { write(cached) }.getOrDefault(false)) true
        else {
            mediaUris.remove(name)
            val uri = resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/$SUBFOLDER")
            })
            if (uri != null && write(uri)) { mediaUris[name] = uri; true } else false
        }
    } catch (_: Throwable) {
        false
    }

    /** Copia visible del resultado según la versión de Android; nunca lanza. Devuelve true si se copió. */
    fun exportVisible(context: Context, name: String, content: ByteArray, docsDir: File): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) copyWithMediaStore(context, name, content)
        else copyContentToVisibleFolder(name, content, docsDir) != null
}
