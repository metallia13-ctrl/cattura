package it.atlante.cattura

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Coda dei ritagli (file PNG nella cache dell'app, così non si perdono se il
 * servizio si riavvia) e salvataggio nella Galleria in Immagini/Atlante/...
 */
object Store {
    /** Un solo thread: aggiunte e salvataggi avvengono sempre nell'ordine giusto. */
    val io: ExecutorService = Executors.newSingleThreadExecutor()

    private var counter = 0

    /** In filesDir (non nella cache): il sistema non la svuota da solo. */
    private fun queueDir(ctx: Context): File =
        File(ctx.filesDir, "coda").apply { mkdirs() }

    fun queuePath(ctx: Context): String = queueDir(ctx).absolutePath

    fun queue(ctx: Context): List<File> =
        queueDir(ctx).listFiles { f -> f.name.endsWith(".png") }
            ?.sortedBy { it.name } ?: emptyList()

    fun queueCount(ctx: Context): Int = queue(ctx).size

    @Synchronized
    fun addToQueue(ctx: Context, bmp: Bitmap): Boolean {
        counter = (counter + 1) % 10000
        val name = String.format(Locale.US, "q_%d_%04d.png", System.currentTimeMillis(), counter)
        val f = File(queueDir(ctx), name)
        return try {
            val ok = FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!ok || !f.exists() || f.length() == 0L) {
                Diag.log(ctx, "PNG non scritto (compress=$ok, dimensione=${f.length()}) in ${f.absolutePath}")
                f.delete()
                false
            } else true
        } catch (t: Throwable) {
            Diag.error(ctx, "addToQueue", t)
            f.delete()
            false
        }
    }

    fun removeLast(ctx: Context): Boolean = queue(ctx).lastOrNull()?.delete() ?: false

    fun clearQueue(ctx: Context) {
        queue(ctx).forEach { it.delete() }
    }

    /** Percorso relativo, es. "Pictures/Atlante/Lazo_2026-12-07_20-30-00" */
    fun newFolder(prefix: String): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ITALY).format(Date())
        return Environment.DIRECTORY_PICTURES + "/Atlante/" + prefix + stamp
    }

    fun prettyFolder(folder: String): String =
        "Immagini/" + folder.removePrefix(Environment.DIRECTORY_PICTURES + "/")

    /** Salva tutta la coda in una nuova cartella. Ritorna (salvate, cartella). */
    fun saveQueue(ctx: Context): Pair<Int, String> {
        val files = queue(ctx)
        if (files.isEmpty()) return Pair(0, "")
        val folder = newFolder("Lazo_")
        var saved = 0
        files.forEachIndexed { i, f ->
            val name = String.format(Locale.US, "img_%03d.png", i + 1)
            val ok = insert(ctx, name, folder, "image/png") { out ->
                f.inputStream().use { it.copyTo(out) }
            }
            if (ok) {
                f.delete()
                saved++
            }
        }
        Diag.log(ctx, "Salvataggio coda: $saved di ${files.size} in $folder")
        return Pair(saved, folder)
    }

    fun saveBitmap(ctx: Context, bmp: Bitmap, name: String, folder: String, jpeg: Boolean): Boolean {
        val mime = if (jpeg) "image/jpeg" else "image/png"
        return insert(ctx, name, folder, mime) { out ->
            if (jpeg) bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            else bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private fun insert(
        ctx: Context,
        name: String,
        folder: String,
        mime: String,
        write: (OutputStream) -> Unit
    ): Boolean {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = try {
            resolver.insert(collection, values)
        } catch (t: Throwable) {
            Diag.error(ctx, "Galleria (insert $folder/$name)", t)
            null
        }
        if (uri == null) {
            Diag.log(ctx, "Galleria: impossibile creare $folder/$name")
            return false
        }
        return try {
            val stream = resolver.openOutputStream(uri) ?: throw IOException("stream non disponibile")
            stream.use { write(it) }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            true
        } catch (t: Throwable) {
            Diag.error(ctx, "Galleria (scrittura $name)", t)
            try { resolver.delete(uri, null, null) } catch (_: Throwable) { }
            false
        }
    }
}
