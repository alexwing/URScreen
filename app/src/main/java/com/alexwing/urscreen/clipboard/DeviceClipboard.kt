package com.alexwing.urscreen.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Lo que se encontró al leer el portapapeles del dispositivo. */
sealed interface ClipRead {
    /** Nada que mandar: vacío, contenido marcado como sensible o de un tipo que no se sincroniza. */
    data object Nothing : ClipRead

    class Found(val item: ClipItem) : ClipRead

    /** Hay algo, pero pasa del tope: [bytes] es su tamaño. */
    class TooLarge(val bytes: Long) : ClipRead
}

/**
 * Resultado de poner un elemento del PC en el portapapeles del dispositivo. En [Done], [notice] es lo que se le enseña
 * al usuario (o `null` si no hace falta decir nada).
 */
sealed interface ApplyResult {
    class Done(val notice: String?) : ApplyResult

    /** Un tipo que todavía no se sabe poner en el portapapeles. */
    data object Unsupported : ApplyResult

    data object Failed : ApplyResult
}

/**
 * El portapapeles del dispositivo. Leerlo solo se puede con la ventana de la app en primer plano (Android 10 o
 * posterior), y desde Android 12 el sistema avisa al usuario cada vez que se lee: por eso [stamp] sirve para saber si
 * hay algo nuevo sin leerlo.
 */
class DeviceClipboard(private val context: Context) {

    private val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** Instante en que se copió lo que hay ahora (0 si no se sabe). Leerlo no cuenta como leer el contenido. */
    fun stamp(): Long = try {
        manager.primaryClipDescription?.timestamp ?: 0L
    } catch (e: RuntimeException) {
        0L
    }

    /** Como [read] (con el tope por defecto de [ClipLimits.DEFAULT_MAX_MB]). */
    fun read(): ClipRead = read(ClipLimits.DEFAULT_MAX_MB * 1024L * 1024L)

    /**
     * Lee lo que hay copiado y lo convierte en un elemento para el PC: texto, o una imagen si es un único uri de imagen,
     * o un ZIP de ficheros si son uris de cualquier otro tipo (hasta 200).
     *
     * Hace E/S: hay que llamarla desde un hilo de fondo. Solo funciona con la ventana de la app en primer plano
     * (Android 10 o posterior). Nunca lanza por un fallo de lectura: en ese caso devuelve [ClipRead.Nothing].
     */
    fun read(maxBytes: Long): ClipRead {
        val clip = try {
            manager.primaryClip
        } catch (e: RuntimeException) {
            Log.w(TAG, "no se pudo leer el portapapeles: ${e.javaClass.simpleName}")
            null
        } ?: return ClipRead.Nothing
        if (clip.itemCount == 0 || isSensitive(clip.description)) return ClipRead.Nothing
        val first = clip.getItemAt(0)
        val text = first.text?.toString()
        if (text != null) {
            if (text.isEmpty()) return ClipRead.Nothing
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > ClipLimits.TEXT_MAX_BYTES) return ClipRead.TooLarge(bytes.size.toLong())
            return ClipRead.Found(ClipItem(ClipKind.TEXT, bytes))
        }
        if (first.uri == null) return ClipRead.Nothing
        val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.take(MAX_READ_URIS)
        return readUriItems(uris, maxBytes, allowImage = true)
    }

    /**
     * Lee los [uris] elegidos en el selector de ficheros de la app. A diferencia de [read], siempre da FILES (también
     * si es una sola imagen). Hace E/S: hay que llamarla desde un hilo de fondo. Como [read], no lanza por fallos de
     * lectura: devuelve [ClipRead.Nothing].
     */
    fun readUris(uris: List<Uri>, maxBytes: Long): ClipRead =
        if (uris.isEmpty()) ClipRead.Nothing else readUriItems(uris.take(MAX_READ_URIS), maxBytes, allowImage = false)

    /**
     * Pone [item], que viene del PC, en el portapapeles del dispositivo. Hace E/S (escribe en la caché de la app y, para
     * los ficheros, en Descargas), así que hay que llamarla desde un hilo de fondo; para el texto basta con cualquiera.
     * No lanza: si algo falla devuelve [ApplyResult.Failed].
     */
    fun apply(item: ClipItem): ApplyResult = try {
        when (item.kind) {
            ClipKind.TEXT -> {
                // Windows separa las líneas con CRLF; en Android basta el LF y el CR sobrante se ve como un carácter raro.
                val text = String(item.bytes, Charsets.UTF_8).replace("\r\n", "\n").replace('\r', '\n')
                set(ClipData.newPlainText(LABEL, text))
                ApplyResult.Done(null)
            }
            ClipKind.IMAGE -> applyImage(item)
            ClipKind.FILES -> applyFiles(item)
        }
    } catch (e: Exception) {
        Log.w(TAG, "no se pudo escribir el portapapeles: ${e.javaClass.simpleName}")
        ApplyResult.Failed
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "no se pudo escribir el portapapeles: sin memoria")
        ApplyResult.Failed
    }

    private fun applyImage(item: ClipItem): ApplyResult {
        val file = File(cacheRoot(), "image-${item.hash.take(8)}.png")
        file.writeBytes(item.bytes)
        set(ClipData.newUri(context.contentResolver, LABEL, fileUri(file)))
        Log.i(TAG, "imagen puesta en el portapapeles: ${item.bytes.size} bytes, ${item.hash.take(8)}")
        return ApplyResult.Done("Imagen del PC copiada (${formatSize(item.bytes.size.toLong())})")
    }

    private fun applyFiles(item: ClipItem): ApplyResult {
        val dir = File(cacheRoot(), item.hash.take(8))
        dir.deleteRecursively()
        dir.mkdirs()
        val base = dir.canonicalPath + File.separator
        val relatives = ClipZip.unpack(item.bytes, MAX_UNPACK_BYTES) { relative ->
            val target = File(dir, relative)
            target.parentFile?.mkdirs()
            // Por si la ruta saneada aun así acaba fuera de la carpeta (p. ej. por un enlace que ya exista).
            if (!target.canonicalPath.startsWith(base)) null else FileOutputStream(target)
        }
        val written = relatives.map { it to File(dir, it) }.filter { it.second.isFile }
        if (written.isEmpty()) {
            Log.w(TAG, "el elemento de ficheros no tenía ninguno utilizable: ${item.hash.take(8)}")
            return ApplyResult.Failed
        }

        val clip = ClipData.newUri(context.contentResolver, LABEL, fileUri(written[0].second))
        for ((_, file) in written.drop(1).take(MAX_CLIP_URIS - 1)) clip.addItem(ClipData.Item(fileUri(file)))
        set(clip)

        val totalBytes = written.sumOf { it.second.length() }
        val copied = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            written.count { (relative, file) -> copyToDownloads(relative, file) }
        } else {
            0
        }
        Log.i(TAG, "ficheros puestos en el portapapeles: ${written.size}, $totalBytes bytes, ${item.hash.take(8)}")

        val count = written.size
        val notice = StringBuilder(
            "$count ${if (count == 1) "archivo" else "archivos"} del PC copiados (${formatSize(totalBytes)})",
        )
        if (copied > 0) notice.append(". También en Descargas/UR Screen")
        return ApplyResult.Done(notice.toString())
    }

    /**
     * Copia [file] a Descargas/UR Screen (con la subcarpeta que indica [relative]) mediante MediaStore. Devuelve `false` si
     * no se pudo; nunca lanza, porque el portapapeles ya está puesto y esto es solo una copia de comodidad.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copyToDownloads(relative: String, file: File): Boolean {
        val resolver = context.contentResolver
        val folder = relative.substringBeforeLast('/', "")
        val pending = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mimeOf(file.name))
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/UR Screen/" + if (folder.isEmpty()) "" else "$folder/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        var row: Uri? = null
        return try {
            val inserted = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pending) ?: return false
            row = inserted
            val output = resolver.openOutputStream(inserted) ?: throw IOException("sin flujo de escritura")
            output.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(inserted, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) {
            Log.w(TAG, "no se pudo copiar a Descargas: ${e.javaClass.simpleName}")
            row?.let { runCatching { resolver.delete(it, null, null) } }
            false
        }
    }

    /** Lee los [uris] como imagen (si [allowImage] y es uno solo de tipo image/) o como ficheros. */
    private fun readUriItems(uris: List<Uri>, maxBytes: Long, allowImage: Boolean): ClipRead = try {
        val single = uris.singleOrNull()
        val imageType = if (allowImage && single != null) typeOf(single)?.takeIf { it.startsWith("image/") } else null
        if (single != null && imageType != null) readImage(single, imageType, maxBytes) else readFiles(uris, maxBytes)
    } catch (e: SecurityException) {
        Log.w(TAG, "sin permiso para leer lo copiado: ${e.javaClass.simpleName}")
        ClipRead.Nothing
    } catch (e: IOException) {
        Log.w(TAG, "no se pudo leer lo copiado: ${e.javaClass.simpleName}")
        ClipRead.Nothing
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "lo copiado no cabe en memoria")
        ClipRead.Nothing
    }

    private fun readImage(uri: Uri, type: String, maxBytes: Long): ClipRead {
        val size = queryMeta(uri).size
        if (type in PASS_THROUGH_TYPES) {
            if (size != null && size > maxBytes) return ClipRead.TooLarge(size)
            val bytes = readCapped(uri, maxBytes) ?: return ClipRead.TooLarge(size ?: (maxBytes + 1))
            Log.i(TAG, "imagen leída: ${bytes.size} bytes, $type")
            return ClipRead.Found(ClipItem(ClipKind.IMAGE, bytes))
        }
        // Otros formatos (webp, heic…): se decodifican y se pasan a PNG, que es lo que entiende el PC.
        val bitmap = open(uri).use { BitmapFactory.decodeStream(it) } ?: run {
            Log.w(TAG, "imagen de tipo $type no decodificable")
            return ClipRead.Nothing
        }
        val png = try {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return ClipRead.Nothing
            out.toByteArray()
        } finally {
            bitmap.recycle()
        }
        if (png.size > maxBytes) return ClipRead.TooLarge(png.size.toLong())
        Log.i(TAG, "imagen convertida a PNG: ${png.size} bytes, desde $type")
        return ClipRead.Found(ClipItem(ClipKind.IMAGE, png))
    }

    private fun readFiles(uris: List<Uri>, maxBytes: Long): ClipRead {
        if (uris.isEmpty()) return ClipRead.Nothing
        val metas = uris.map { queryMeta(it) }
        val sizes = metas.map { it.size ?: 0L }
        val names = uniqueNames(uris.mapIndexed { i, uri -> metas[i].name ?: fallbackName(uri) })
        val sources = uris.indices.map { i -> ZipSource(names[i], sizes[i]) { open(uris[i]) } }
        return try {
            val zip = ClipZip.pack(sources, maxBytes)
            Log.i(TAG, "ficheros leídos: ${sources.size}, ${sizes.sum()} bytes, zip de ${zip.size} bytes")
            ClipRead.Found(ClipItem(ClipKind.FILES, zip))
        } catch (e: ClipTooLargeException) {
            Log.w(TAG, "ficheros demasiado grandes: ${sizes.sum()} bytes")
            ClipRead.TooLarge(sizes.sum())
        }
    }

    /** Lee el contenido de [uri] si cabe en [limit]; `null` si pasa del tope. */
    private fun readCapped(uri: Uri, limit: Long): ByteArray? {
        return open(uri).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER_SIZE)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > limit) return null
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    }

    /** Tamaño, nombre (ambos pueden ser `null`) del uri, según el proveedor. Una consulta, sin leer el contenido. */
    private fun queryMeta(uri: Uri): Meta {
        val cursor = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
        } catch (e: IllegalArgumentException) {
            null
        } ?: return Meta(null, null)
        return cursor.use { c ->
            if (!c.moveToFirst()) return@use Meta(null, null)
            val nameIndex = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = c.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameIndex >= 0 && !c.isNull(nameIndex)) c.getString(nameIndex) else null
            val size = if (sizeIndex >= 0 && !c.isNull(sizeIndex)) c.getLong(sizeIndex) else null
            Meta(name?.takeIf { it.isNotBlank() }, size?.takeIf { it >= 0 })
        }
    }

    private fun typeOf(uri: Uri): String? = context.contentResolver.getType(uri)

    private fun open(uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw IOException("sin flujo de lectura para el uri")

    private fun fallbackName(uri: Uri): String =
        uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "archivo"

    private fun fileUri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.clipfiles", file)

    /**
     * La carpeta `cacheDir/clip/` donde se deja lo que llega del PC. Antes de devolverla borra lo que tenga más de un día.
     */
    private fun cacheRoot(): File {
        val root = File(context.cacheDir, "clip")
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS
        root.listFiles()?.forEach { if (it.lastModified() < cutoff) it.deleteRecursively() }
        root.mkdirs()
        return root
    }

    private fun mimeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(File(name).extension.lowercase()) ?: "application/octet-stream"

    private fun set(clip: ClipData) {
        // Le dice al sistema que viene de otro dispositivo: en Android 13+ así no enseña el contenido en la vista previa.
        clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_REMOTE_DEVICE, true) }
        manager.setPrimaryClip(clip)
    }

    private fun isSensitive(description: ClipDescription): Boolean =
        description.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true

    /** Metadatos de un uri: nombre y tamaño, si el proveedor los da. */
    private class Meta(val name: String?, val size: Long?)

    companion object {
        private const val TAG = "URClip"
        private const val LABEL = "UR Screen"
        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
        private const val EXTRA_IS_REMOTE_DEVICE = "android.content.extra.IS_REMOTE_DEVICE"

        /** Máximo de uris que se recogen de un portapapeles o del selector. */
        private const val MAX_READ_URIS = 200

        /** Máximo de uris que se ponen en el portapapeles del dispositivo al llegar ficheros del PC. */
        private const val MAX_CLIP_URIS = 50

        /** Tope de lo descomprimido de un elemento `files` que llega del PC (50 MiB). */
        private const val MAX_UNPACK_BYTES = 50L * 1024 * 1024

        /** Antigüedad a partir de la cual se borra lo de `cacheDir/clip/` (1 día). */
        private const val MAX_AGE_MS = 24L * 60 * 60 * 1000

        private const val BUFFER_SIZE = 64 * 1024
        private const val MIB = 1024L * 1024

        /** Tipos que el PC acepta tal cual; el resto de imágenes se convierte a PNG. */
        private val PASS_THROUGH_TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/bmp")

        /** Lo que Android pone en el portapapeles cuando el texto de PC trae saltos CRLF: se guarda con LF. */
        fun normalizeText(bytes: ByteArray): ByteArray =
            String(bytes, Charsets.UTF_8).replace("\r\n", "\n").replace('\r', '\n').toByteArray(Charsets.UTF_8)

        /**
         * Nombres de fichero únicos y seguros para el ZIP, en el mismo orden que [rawNames]. Se queda con el último segmento
         * de cada nombre (sin carpetas), lo pasa por [ClipZip.sanitize] y, si ya hay otro igual (sin distinguir mayúsculas,
         * como en Windows), añade ` (2)`, ` (3)`… antes de la extensión. Lo que se compara es el nombre ya saneado.
         */
        internal fun uniqueNames(rawNames: List<String>): List<String> {
            val taken = HashSet<String>()
            return rawNames.map { raw ->
                val base = raw.replace('\\', '/').substringAfterLast('/')
                val first = ClipZip.sanitize(base) ?: "archivo"
                var name = first
                var n = 2
                while (!taken.add(name.lowercase())) {
                    name = ClipZip.sanitize(withSuffix(first, n)) ?: "archivo ($n)"
                    n++
                }
                name
            }
        }

        /** `informe.pdf` con [n] → `informe (2).pdf`; sin extensión, `notas (2)`. */
        internal fun withSuffix(name: String, n: Int): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
        }

        /** Tamaño para mostrar: KB por debajo de 1 MiB, MB si no. */
        internal fun formatSize(bytes: Long): String =
            if (bytes < MIB) "%.1f KB".format(bytes / 1024.0) else "%.1f MB".format(bytes.toDouble() / MIB)
    }
}
