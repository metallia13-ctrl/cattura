package it.atlante.cattura

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro di diagnostica, visibile nell'app (sezione 5). Tiene le ultime 300 righe. */
object Diag {
    private const val MAX_LINES = 300

    private fun file(ctx: Context): File = File(ctx.filesDir, "diagnostica.txt")

    @Synchronized
    fun log(ctx: Context, msg: String) {
        try {
            val f = file(ctx)
            val time = SimpleDateFormat("dd/MM HH:mm:ss", Locale.ITALY).format(Date())
            val lines = if (f.exists()) f.readLines().toMutableList() else mutableListOf()
            lines.add("$time  $msg")
            val keep = if (lines.size > MAX_LINES) lines.takeLast(MAX_LINES) else lines
            f.writeText(keep.joinToString("\n"))
        } catch (_: Throwable) {
        }
    }

    fun error(ctx: Context, where: String, t: Throwable) {
        log(ctx, "ERRORE in $where: ${t.javaClass.simpleName}: ${t.message}")
    }

    @Synchronized
    fun read(ctx: Context): String {
        return try {
            val f: File = file(ctx)
            val text: String = if (f.exists()) f.readText() else ""
            if (text.isBlank()) "(vuoto)" else text
        } catch (t: Throwable) {
            "Impossibile leggere: ${t.message}"
        }
    }

    @Synchronized
    fun clear(ctx: Context) {
        try { file(ctx).delete() } catch (_: Throwable) { }
    }
}
