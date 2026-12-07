package it.atlante.cattura

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException
import java.util.Locale

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var col: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var queueText: TextView
    private lateinit var pdfText: TextView
    private lateinit var fromEt: EditText
    private lateinit var toEt: EditText
    private lateinit var diagText: TextView
    private lateinit var banner: TextView
    private lateinit var makePdfText: TextView
    private lateinit var openPdfButton: Button
    private var lastPdf: Uri? = null

    @Volatile
    private var makingPdf = false

    @Volatile
    private var importing = false

    companion object {
        private const val REQ_PDF = 42
        private const val REQ_IMAGES = 43
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(48))
        }
        val scroll = ScrollView(this)
        scroll.addView(col)
        setContentView(scroll)

        banner = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF2E7D32.toInt())
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
        }
        col.addView(banner, lp(0))

        // Notifiche: senza questo permesso Android 13+ blocca anche i messaggi a comparsa
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 7)
        }

        // 1 — servizio
        section("1 · Attiva il pulsante flottante")
        statusText = label("")
        button("Apri impostazioni Accessibilità") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        note(
            "In Accessibilità → App installate → Atlante Cattura → attiva.\n" +
                "Se l'interruttore è grigio (\"impostazione con limitazioni\"): tocca il pulsante qui sotto, " +
                "poi ⋮ in alto a destra → \"Consenti impostazioni con limitazioni\", e riprova."
        )
        button("Mostra / nascondi il pannello flottante") {
            val svc = CaptureService.instance
            when {
                svc == null -> toast("Prima attiva il servizio nelle impostazioni Accessibilità")
                svc.isPanelShown() -> svc.hidePanel()
                else -> svc.showPanelAgain()
            }
            ui.postDelayed({ refresh() }, 300)
        }
        note("Puoi nasconderlo anche con la ✕ sul pannello. Tocca ⋮⋮ per rimpicciolirlo (resta solo la maniglia).")
        button("Info app (sblocca impostazioni con limitazioni)") {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }

        // 2 — lazo
        section("2 · Ritaglio col lazo")
        note(
            "✂ = screenshot e lazo con la S Pen. \"+ Altra\" mette in coda e ti lascia cerchiarne un'altra " +
                "sulla stessa schermata; \"✓ Fatto\" torna all'app. Sfoglia, ripeti, e alla fine premi 💾 " +
                "per salvare tutta la coda in una cartella di Immagini/Atlante."
        )
        label("Fuori dal lazo:").setTypeface(null, Typeface.BOLD)
        radio(
            Prefs.KEY_MASK,
            listOf(
                Prefs.MASK_WHITE to "Bianco (consigliato per il Notebook)",
                Prefs.MASK_TRANSPARENT to "Trasparente (PNG)",
                Prefs.MASK_RECT to "Nessuna maschera: tieni tutto il riquadro del lazo"
            )
        )
        label("Quando premi 💾 salva:").setTypeface(null, Typeface.BOLD)
        radio(
            Prefs.KEY_QUEUE_FORMAT,
            listOf(
                Prefs.FORMAT_BOTH to "Immagini + un PDF con tutti i ritagli",
                Prefs.FORMAT_IMAGES to "Solo le immagini",
                Prefs.FORMAT_PDF to "Solo il PDF"
            )
        )
        queueText = label("")
        button("💾 Salva tutta la coda") {
            Store.io.execute {
                val msg = try {
                    Store.saveQueue(this).message
                } catch (t: Throwable) {
                    Diag.error(this, "salva coda (app)", t)
                    "Errore nel salvataggio (vedi Diagnostica)"
                }
                ui.post {
                    refresh()
                    CaptureService.instance?.refreshBadge()
                    toast(msg)
                }
            }
        }
        button("Svuota la coda") {
            Store.io.execute {
                try { Store.clearQueue(this) } catch (t: Throwable) { Diag.error(this, "svuota coda", t) }
                ui.post {
                    refresh()
                    CaptureService.instance?.refreshBadge()
                }
            }
        }

        // 3 — sfoglia automatico
        section("3 · Sfoglia automatico (PDF aperto in Chrome o in un'altra app)")
        note(
            "Apri il PDF alla prima pagina e premi ▶ sul pannello. Disegna il riquadro della pagina " +
                "(così esclude barre e menu) e premi ▶ Avvia. L'app salva la pagina, scorre, aspetta e ripete; " +
                "si ferma da sola quando la pagina non cambia più. Premi ■ per fermarla prima."
        )
        number("Pagine massime (0 = fino alla fine)", Prefs.KEY_MAX_PAGES)
        number("Attesa dopo ogni scorrimento (millisecondi)", Prefs.KEY_DELAY)
        label("Come passare alla pagina successiva:").setTypeface(null, Typeface.BOLD)
        radio(
            Prefs.KEY_SCROLL,
            listOf(
                Prefs.SCROLL_UP to "Trascina verso l'alto (PDF a scorrimento verticale)",
                Prefs.SCROLL_LEFT to "Trascina verso sinistra (PDF a pagine affiancate)",
                Prefs.SCROLL_PAGE to "\"Pagina giù\" dell'accessibilità (prova se il trascinamento sbaglia)"
            )
        )
        number("Ampiezza del trascinamento (% del riquadro, 10–90)", Prefs.KEY_PCT)
        label("Alla fine:").setTypeface(null, Typeface.BOLD)
        radio(
            Prefs.KEY_AUTO_PDF,
            listOf(
                Prefs.AUTO_PDF_ONLY to "Solo il PDF (nessuna immagine nella Galleria)",
                Prefs.AUTO_BOTH to "Immagini + PDF",
                Prefs.AUTO_IMAGES to "Solo le immagini"
            )
        )
        note(
            "Suggerimento: zooma in modo che una pagina riempia il riquadro e regola l'ampiezza finché " +
                "ogni scorrimento porta esattamente alla pagina dopo (prova prima con 3 pagine)."
        )

        // 4 — importa PDF
        section("4 · Importa un PDF scaricato (qualità migliore)")
        note(
            "Se il PDF è un file sul tablet, questo è meglio dello sfoglia automatico: ogni pagina diventa " +
                "un'immagine nitida, senza screenshot."
        )
        fromEt = numberField("Dalla pagina", "1")
        toEt = numberField("Alla pagina (vuoto = fino alla fine)", "")
        number("Larghezza immagini in pixel (600–4000)", Prefs.KEY_PDF_WIDTH)
        button("Scegli il PDF e converti") {
            if (importing) {
                toast("Conversione già in corso")
            } else {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/pdf"
                }
                startActivityForResult(i, REQ_PDF)
            }
        }
        pdfText = label("")

        // 4b — PDF da immagini
        section("PDF da immagini già salvate")
        note(
            "Scegli le immagini (anche tutte quelle di una cartella Pagine_… o Lazo_…): diventano un PDF " +
                "in Download/Atlante, una pagina per immagine, nell'ordine dei nomi dei file."
        )
        button("Scegli le immagini e crea il PDF") {
            if (makingPdf) {
                toast("Creazione del PDF già in corso")
            } else {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                startActivityForResult(i, REQ_IMAGES)
            }
        }
        makePdfText = label("")
        openPdfButton = Button(this).apply {
            text = "Apri l'ultimo PDF creato"
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener { openLastPdf() }
        }
        col.addView(openPdfButton, lp())

        // 5 — diagnostica
        section("5 · Diagnostica")
        note(
            "Se qualcosa non va, qui compare cosa è successo. \"Prova la coda\" aggiunge un'immagine di prova: " +
                "se il contatore sale, il salvataggio funziona e il problema è nel lazo."
        )
        button("Prova la coda (immagine di prova)") {
            Store.io.execute {
                val ok = try {
                    val b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
                    b.eraseColor(0xFF1E88E5.toInt())
                    Store.addToQueue(this, b)
                } catch (t: Throwable) {
                    Diag.error(this, "prova coda", t)
                    false
                }
                Diag.log(this, "Prova coda: ${if (ok) "OK" else "FALLITA"}")
                ui.post {
                    toast(if (ok) "Immagine di prova aggiunta" else "Prova fallita: leggi qui sotto")
                    CaptureService.instance?.refreshBadge()
                    refresh()
                }
            }
        }
        button("Copia la diagnostica (per incollarla in chat)") {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Atlante Cattura", diagnosticReport()))
            toast("Copiata")
        }
        button("Cancella la diagnostica") {
            Diag.clear(this)
            refresh()
        }
        diagText = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(0xFFF1F3F4.toInt())
        }
        col.addView(diagText, lp())
    }

    private fun diagnosticReport(): String {
        val info = "Atlante Cattura ${appVersion()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
            "${Build.MANUFACTURER} ${Build.MODEL} · servizio ${if (CaptureService.instance != null) "attivo" else "spento"} · " +
            "coda ${Store.queueCount(this)} in ${Store.queuePath(this)}"
        return info + "\n\n" + Diag.read(this)
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Exception) {
        "?"
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStart() {
        super.onStart()
        // Aprire l'app fa ricomparire il pannello, se era stato nascosto con ✕
        val svc = CaptureService.instance
        if (svc != null && !svc.isPanelShown()) {
            svc.showPanelAgain()
            ui.postDelayed({ refresh() }, 300)
        }
    }

    private fun refresh() {
        val svc = CaptureService.instance
        val on = svc != null
        statusText.text = when {
            svc == null -> "⚠️ Servizio non attivo"
            svc.isPanelShown() -> "✅ Servizio attivo: il pannello è sul bordo dello schermo"
            else -> "✅ Servizio attivo · pannello nascosto"
        }
        statusText.setTextColor(if (on) 0xFF2E7D32.toInt() else 0xFFC62828.toInt())
        val n = Store.queueCount(this)
        queueText.text = "Immagini in coda: $n"
        diagText.text = diagnosticReport()
    }

    // ---------------------------------------------------------------- PDF

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PDF && resultCode == RESULT_OK) {
            data?.data?.let { importPdf(it) }
        }
        if (requestCode == REQ_IMAGES && resultCode == RESULT_OK && data != null) {
            val uris = ArrayList<Uri>()
            val clip = data.clipData
            if (clip != null) {
                for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { uris.add(it) }
            } else {
                data.data?.let { uris.add(it) }
            }
            if (uris.isEmpty()) toast("Nessuna immagine scelta") else makePdfFromImages(uris)
        }
    }

    private fun displayName(uri: Uri): String {
        var name = "documento"
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) name = c.getString(idx) ?: name
                }
            }
        } catch (_: Exception) { }
        val clean = name.removeSuffix(".pdf").removeSuffix(".PDF")
            .replace(Regex("[^A-Za-z0-9À-ÿ_-]+"), "_").trim('_')
        return clean.take(40).ifEmpty { "documento" }
    }

    private fun fileName(uri: Uri): String {
        var name: String? = null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) name = c.getString(idx)
                }
            }
        } catch (_: Exception) { }
        return name ?: uri.lastPathSegment ?: ""
    }

    private fun makePdfFromImages(picked: List<Uri>) {
        makingPdf = true
        makePdfText.text = "Preparo ${picked.size} immagini…"
        Thread {
            var msg: String
            try {
                val sorted = picked.map { Pair(it, fileName(it)) }
                    .sortedWith { a, b -> PdfMaker.naturalOrder.compare(a.second, b.second) }
                    .map { it.first }
                val stamp = Store.newFolder("PDF_").substringAfterLast('/').removePrefix("PDF_")
                val name = "Immagini_$stamp.pdf"
                val res = Store.savePdf(this, name) { out ->
                    PdfMaker.write(out, sorted.size, { i -> PdfMaker.decodeUri(this, sorted[i]) }) { done ->
                        ui.post { makePdfText.text = "Pagina $done di ${sorted.size}…" }
                    }
                }
                msg = if (res.first > 0) {
                    val u = res.second
                    ui.post {
                        lastPdf = u
                        openPdfButton.visibility = View.VISIBLE
                    }
                    "✅ PDF di ${res.first} pagine in Download/Atlante/$name"
                } else {
                    "❌ PDF non creato: nessuna immagine leggibile"
                }
            } catch (e: OutOfMemoryError) {
                msg = "❌ Memoria esaurita durante il PDF"
            } catch (e: Exception) {
                Diag.error(this, "PDF da immagini", e)
                msg = "❌ Errore: ${e.message}"
            }
            makingPdf = false
            val finalMsg = msg
            ui.post {
                makePdfText.text = finalMsg
                toast(finalMsg)
            }
        }.start()
    }

    private fun openLastPdf() {
        val u = lastPdf ?: return
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(u, "application/pdf")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            )
        } catch (e: Exception) {
            toast("Nessuna app per aprire PDF: lo trovi in Download/Atlante")
        }
    }

    private fun importPdf(uri: Uri) {
        importing = true
        val from = fromEt.text.toString().trim().toIntOrNull() ?: 1
        val to = toEt.text.toString().trim().toIntOrNull() ?: 0
        val width = Prefs.get(this, Prefs.KEY_PDF_WIDTH).coerceIn(600, 4000)
        val docName = displayName(uri)
        pdfText.text = "Apro il PDF…"
        Thread {
            var msg = ""
            try {
                val pfd = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IOException("file non leggibile")
                pfd.use { fd ->
                    PdfRenderer(fd).use { renderer ->
                        val total = renderer.pageCount
                        if (total <= 0) throw IOException("il PDF non ha pagine")
                        val start = from.coerceIn(1, total)
                        val end = (if (to <= 0) total else to).coerceIn(start, total)
                        val folder = Store.newFolder("PDF_${docName}_")
                        var saved = 0
                        for (p in start..end) {
                            renderer.openPage(p - 1).use { page ->
                                val scale = width.toFloat() / page.width.coerceAtLeast(1)
                                val h = (page.height * scale).toInt().coerceIn(1, 12000)
                                val bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val name = String.format(Locale.US, "pagina_%03d.jpg", p)
                                if (Store.saveBitmap(this, bmp, name, folder, true)) saved++
                                bmp.recycle()
                            }
                            val done = p
                            ui.post { pdfText.text = "Pagina $done di $end…" }
                        }
                        msg = "✅ Fatto: $saved pagine salvate in ${Store.prettyFolder(folder)}"
                    }
                }
            } catch (e: SecurityException) {
                msg = "❌ Il PDF è protetto da password: aprilo e salvalo senza password, oppure usa lo sfoglia automatico"
            } catch (e: OutOfMemoryError) {
                msg = "❌ Memoria esaurita: abbassa la larghezza delle immagini e riprova"
            } catch (e: Exception) {
                Diag.error(this, "importa PDF", e)
                msg = "❌ Errore: ${e.message}"
            }
            importing = false
            val finalMsg = msg
            ui.post { pdfText.text = finalMsg }
        }.start()
    }

    // ---------------------------------------------------------------- piccoli costruttori di UI

    /** Messaggio in cima alla pagina (i Toast possono essere bloccati dal sistema). */
    private fun toast(s: String) {
        banner.text = s
        banner.visibility = View.VISIBLE
        (col.parent as? ScrollView)?.smoothScrollTo(0, 0)
        ui.removeCallbacks(hideBanner)
        ui.postDelayed(hideBanner, 6000)
    }

    private val hideBanner = Runnable { banner.visibility = View.GONE }

    private fun lp(top: Int = 6): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(top) }

    private fun section(title: String) {
        val t = TextView(this).apply {
            text = title
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFF1E88E5.toInt())
        }
        col.addView(t, lp(26))
    }

    private fun label(s: String): TextView {
        val t = TextView(this).apply {
            text = s
            textSize = 15f
        }
        col.addView(t, lp())
        return t
    }

    private fun note(s: String) {
        val t = TextView(this).apply {
            text = s
            textSize = 13.5f
            setTextColor(0xFF616161.toInt())
        }
        col.addView(t, lp())
    }

    private fun button(label: String, onClick: () -> Unit) {
        val b = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }
        col.addView(b, lp())
    }

    private fun radio(key: String, options: List<Pair<Int, String>>) {
        val group = RadioGroup(this)
        val current = Prefs.get(this, key)
        val ids = HashMap<Int, Int>()
        for ((value, label) in options) {
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = label
                textSize = 14.5f
            }
            ids[rb.id] = value
            group.addView(rb)
            if (value == current) rb.isChecked = true
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            ids[checkedId]?.let { Prefs.setInt(this, key, it) }
        }
        col.addView(group, lp())
    }

    private fun numberField(title: String, initial: String): EditText {
        label(title)
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(initial)
            setSingleLine()
        }
        col.addView(et, lp(0))
        return et
    }

    /** Campo numerico salvato subito nelle impostazioni. */
    private fun number(title: String, key: String) {
        val et = numberField(title, Prefs.get(this, key).toString())
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                s?.toString()?.trim()?.toIntOrNull()?.let { Prefs.setInt(this@MainActivity, key, it) }
            }
        })
    }
}
