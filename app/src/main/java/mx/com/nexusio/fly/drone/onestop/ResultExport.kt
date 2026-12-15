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

    /**
     * Con Android 10+ y targetSdk 30 el acceso directo a `Documents` ya no está permitido (almacenamiento con ámbito),
     * así que se escribe con MediaStore en `Documents/Nexus/inspecciones`. Devuelve true si la copia quedó hecha; nunca lanza.
     */
    fun copyWithMediaStore(context: Context, source: File): Boolean = try {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri("external")
        val relative = "Documents/$SUBFOLDER"
        // Si la app ya creó la copia, se sobrescribe en vez de crear «nombre (1).json».
        val existing = resolver.query(
            collection, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf(source.name, "$relative%"), null,
        )?.use { c -> if (c.moveToFirst()) android.content.ContentUris.withAppendedId(collection, c.getLong(0)) else null }
        val uri = existing ?: resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
        })
        if (uri == null) false
        else resolver.openOutputStream(uri, "wt")?.use { out -> source.inputStream().use { it.copyTo(out) }; true } ?: false
    } catch (_: Throwable) {
        false
    }

    /** Copia visible del resultado según la versión de Android; nunca lanza. Devuelve true si se copió. */
    fun exportVisible(context: Context, source: File, docsDir: File): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) copyWithMediaStore(context, source)
        else copyToVisibleFolder(source, docsDir) != null
}
