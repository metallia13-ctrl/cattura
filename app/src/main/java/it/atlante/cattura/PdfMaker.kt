package it.atlante.cattura

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * Scrive un PDF in cui ogni immagine è una pagina (larghezza A4, altezza in proporzione).
 * Le immagini sono inserite come JPEG: file molto più leggeri del PdfDocument di Android.
 * Lavora un'immagine alla volta, quindi regge anche centinaia di pagine.
 */
object PdfMaker {
    private const val PAGE_W = 595f       // larghezza A4 in punti
    const val MAX_W = 2000                // pixel massimi in larghezza per pagina
    private const val JPEG_QUALITY = 88

    private class CountingStream(private val out: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) {
            out.write(b)
            count++
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
        override fun flush() = out.flush()
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)

    /** Ritorna il numero di pagine scritte (0 = nessuna). */
    fun write(out: OutputStream, count: Int, load: (Int) -> Bitmap?, onPage: ((Int) -> Unit)?): Int {
        val cs = CountingStream(BufferedOutputStream(out, 1 shl 16))
        val offsets = HashMap<Int, Long>()
        fun str(s: String) = cs.write(s.toByteArray(Charsets.ISO_8859_1))

        str("%PDF-1.4\n%âãÏÓ\n")
        offsets[1] = cs.count
        str("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        var next = 3
        val kids = ArrayList<Int>()
        for (i in 0 until count) {
            val bmp: Bitmap = try {
                load(i)
            } catch (t: Throwable) {
                null
            } ?: continue
            val w = bmp.width
            val h = bmp.height
            if (w < 1 || h < 1) continue
            val jpeg = toJpeg(bmp)
            bmp.recycle()
            val pageH = PAGE_W * h / w

            val img = next++
            val content = next++
            val page = next++

            offsets[img] = cs.count
            str(
                "$img 0 obj\n<< /Type /XObject /Subtype /Image /Width $w /Height $h " +
                    "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n"
            )
            cs.write(jpeg)
            str("\nendstream\nendobj\n")

            val c = "q ${fmt(PAGE_W)} 0 0 ${fmt(pageH)} 0 0 cm /Im0 Do Q".toByteArray(Charsets.ISO_8859_1)
            offsets[content] = cs.count
            str("$content 0 obj\n<< /Length ${c.size} >>\nstream\n")
            cs.write(c)
            str("\nendstream\nendobj\n")

            offsets[page] = cs.count
            str(
                "$page 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${fmt(PAGE_W)} ${fmt(pageH)}] " +
                    "/Resources << /XObject << /Im0 $img 0 R >> >> /Contents $content 0 R >>\nendobj\n"
            )
            kids.add(page)
            onPage?.invoke(kids.size)
        }

        offsets[2] = cs.count
        str("2 0 obj\n<< /Type /Pages /Kids [${kids.joinToString(" ") { "$it 0 R" }}] /Count ${kids.size} >>\nendobj\n")

        val xref = cs.count
        val total = next
        str("xref\n0 $total\n0000000000 65535 f \n")
        for (n in 1 until total) {
            str(String.format(Locale.US, "%010d 00000 n \n", offsets[n] ?: 0L))
        }
        str("trailer\n<< /Size $total /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        cs.flush()
        return kids.size
    }

    /** JPEG su sfondo bianco (le parti trasparenti dei ritagli non diventano nere). */
    private fun toJpeg(src: Bitmap): ByteArray {
        val flat = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(flat)
        c.drawColor(Color.WHITE)
        c.drawBitmap(src, 0f, 0f, null)
        val bos = ByteArrayOutputStream()
        flat.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bos)
        flat.recycle()
        return bos.toByteArray()
    }

    private fun decodeScaled(open: () -> InputStream?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_W) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val b = open()?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        if (b.width <= MAX_W) return b
        val newH = (b.height.toLong() * MAX_W / b.width).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(b, MAX_W, newH, true)
        if (scaled !== b) b.recycle()
        return scaled
    }

    fun decodeFile(f: File): Bitmap? = decodeScaled { f.inputStream() }

    fun decodeUri(ctx: Context, uri: Uri): Bitmap? = decodeScaled { ctx.contentResolver.openInputStream(uri) }

    /** Ordine "naturale": img_2 prima di img_10. */
    val naturalOrder: Comparator<String> = Comparator { a, b ->
        val ra = Regex("\\d+|\\D+").findAll(a.lowercase(Locale.ROOT)).map { it.value }.toList()
        val rb = Regex("\\d+|\\D+").findAll(b.lowercase(Locale.ROOT)).map { it.value }.toList()
        var i = 0
        var result = 0
        while (i < ra.size && i < rb.size && result == 0) {
            val x = ra[i]
            val y = rb[i]
            result = if (x[0].isDigit() && y[0].isDigit()) {
                val nx = x.trimStart('0').ifEmpty { "0" }
                val ny = y.trimStart('0').ifEmpty { "0" }
                if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
            } else {
                x.compareTo(y)
            }
            i++
        }
        if (result != 0) result else ra.size - rb.size
    }
}
