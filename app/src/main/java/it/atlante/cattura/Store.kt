package it.atlante.cattura

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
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

    class QueueResult(val saved: Int, val message: String)

    /**
     * Salva tutta la coda come immagini, come PDF o entrambi (impostazione nell'app).
     * I file in coda vengono cancellati solo se tutto è andato a buon fine.
     */
    fun saveQueue(ctx: Context): QueueResult {
        val files = queue(ctx)
        if (files.isEmpty()) return QueueResult(0, "La coda è vuota: prima ritaglia con ✂")
        val format = Prefs.get(ctx, Prefs.KEY_QUEUE_FORMAT)
        val folder = newFolder("Lazo_")
        val parts = ArrayList<String>()
        var savedImages = 0
        var pdfPages = 0
        val savedFiles = ArrayList<File>()

        if (format != Prefs.FORMAT_PDF) {
            files.forEachIndexed { i, f ->
                val name = String.format(Locale.US, "img_%03d.png", i + 1)
                val ok = insert(ctx, name, folder, "image/png") { out ->
                    f.inputStream().use { it.copyTo(out) }
                }
                if (ok) {
                    savedImages++
                    savedFiles.add(f)
                }
            }
            parts.add("$savedImages immagini in ${prettyFolder(folder)}")
        }
        if (format != Prefs.FORMAT_IMAGES) {
            val pdfName = folder.substringAfterLast('/') + ".pdf"
            pdfPages = savePdf(ctx, pdfName) { out ->
                PdfMaker.write(out, files.size, { i -> PdfMaker.decodeFile(files[i]) }, null)
            }.first
            parts.add(if (pdfPages > 0) "PDF di $pdfPages pagine in Download/Atlante/$pdfName" else "PDF NON creato")
        }

        when (format) {
            Prefs.FORMAT_IMAGES -> savedFiles.forEach { it.delete() }
            Prefs.FORMAT_PDF -> if (pdfPages > 0) files.forEach { it.delete() }
            else -> if (pdfPages > 0 && savedImages == files.size) files.forEach { it.delete() }
        }
        val msg = "Salvato: " + parts.joinToString(" · ")
        Diag.log(ctx, "Salvataggio coda (${files.size}): $msg")
        return QueueResult(maxOf(savedImages, pdfPages), msg)
    }

    /**
     * Crea un PDF in Download/Atlante. [write] scrive il contenuto e ritorna le pagine.
     * Ritorna (pagine, uri); con 0 pagine il file viene eliminato.
     */
    fun savePdf(ctx: Context, fileName: String, write: (OutputStream) -> Int): Pair<Int, Uri?> {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Atlante")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        } catch (t: Throwable) {
            Diag.error(ctx, "PDF (insert $fileName)", t)
            null
        }
        if (uri == null) {
            Diag.log(ctx, "PDF: impossibile creare $fileName")
            return Pair(0, null)
        }
        return try {
            val stream = resolver.openOutputStream(uri) ?: throw IOException("stream non disponibile")
            val pages = stream.use { write(it) }
            if (pages <= 0) {
                resolver.delete(uri, null, null)
                Diag.log(ctx, "PDF $fileName: nessuna pagina valida")
                Pair(0, null)
            } else {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                Diag.log(ctx, "PDF creato: $fileName ($pages pagine)")
                Pair(pages, uri)
            }
        } catch (t: Throwable) {
            Diag.error(ctx, "PDF (scrittura $fileName)", t)
            try { resolver.delete(uri, null, null) } catch (_: Throwable) { }
            Pair(0, null)
        }
    }

    fun saveJpegFile(ctx: Context, src: File, name: String, folder: String): Boolean =
        insert(ctx, name, folder, "image/jpeg") { out -> src.inputStream().use { it.copyTo(out) } }

    fun saveBitmap(ctx: Context, bmp: Bitmap, name: String, folder: String, jpeg: Boolean): Boolean =
        saveBitmapUri(ctx, bmp, name, folder, jpeg) != null

    fun saveBitmapUri(ctx: Context, bmp: Bitmap, name: String, folder: String, jpeg: Boolean): Uri? {
        val mime = if (jpeg) "image/jpeg" else "image/png"
        return insertUri(ctx, name, folder, mime) { out ->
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
    ): Boolean = insertUri(ctx, name, folder, mime, write) != null

    private fun insertUri(
        ctx: Context,
        name: String,
        folder: String,
        mime: String,
        write: (OutputStream) -> Unit
    ): Uri? {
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
            return null
        }
        return try {
            val stream = resolver.openOutputStream(uri) ?: throw IOException("stream non disponibile")
            stream.use { write(it) }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            uri
        } catch (t: Throwable) {
            Diag.error(ctx, "Galleria (scrittura $name)", t)
            try { resolver.delete(uri, null, null) } catch (_: Throwable) { }
            null
        }
    }
}
