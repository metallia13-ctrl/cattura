package it.atlante.cattura

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.Locale

/**
 * Servizio di accessibilità: pannello flottante, screenshot, lazo, sfoglia automatico.
 * Usare l'accessibilità permette screenshot e gesti senza chiedere ogni volta
 * il permesso di registrare lo schermo.
 */
class CaptureService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: CaptureService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null

    private var panel: LinearLayout? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var btnSave: TextView? = null
    private var btnAuto: TextView? = null
    private var panelBody: LinearLayout? = null
    private var overlay: View? = null
    private var busy = false

    // Dimensioni dell'ultimo screenshot (= pixel reali dello schermo)
    private var screenW = 0
    private var screenH = 0

    // Sfoglia automatico
    private var autoRunning = false
    private var autoGen = 0
    private var autoRegion: Rect? = null
    private var autoFolder = ""
    private var autoPage = 0
    private var autoSame = 0
    private var autoPrev: IntArray? = null
    private var autoUris: MutableList<Uri> = Collections.synchronizedList(ArrayList())
    private var autoFiles: MutableList<File> = Collections.synchronizedList(ArrayList())
    private var autoMode = Prefs.AUTO_BOTH
    private var autoTmp: File? = null

    // ---------------------------------------------------------------- ciclo di vita

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        if (Prefs.getInt(this, Prefs.KEY_PANEL_HIDDEN, 0) == 0) showPanel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        autoRunning = false
        autoGen++
        removeOverlay()
        hideBubble()
        panel?.let { p -> try { wm?.removeView(p) } catch (_: Exception) { } }
        panel = null
        instance = null
    }

    // ---------------------------------------------------------------- utilità UI

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /**
     * Messaggio a fumetto disegnato dal servizio stesso. I Toast di sistema non
     * compaiono se le notifiche dell'app sono disattivate (default per le app
     * installate da APK su Android 13+), quindi non li usiamo.
     */
    private var bubble: TextView? = null
    private val hideBubbleRunnable = Runnable { hideBubble() }

    private fun toast(msg: String) {
        handler.post { showBubble(msg) }
    }

    private fun showBubble(msg: String) {
        Diag.log(this, "Messaggio: $msg")
        val w = wm ?: return
        handler.removeCallbacks(hideBubbleRunnable)
        val existing = bubble
        if (existing != null) {
            existing.text = msg
        } else {
            val tv = TextView(this).apply {
                text = msg
                setTextColor(Color.WHITE)
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(12), dp(18), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(0xF0323232.toInt())
                }
                maxWidth = dp(480)
            }
            val lp = WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(60)
            }
            try {
                w.addView(tv, lp)
                bubble = tv
            } catch (t: Throwable) {
                Diag.error(this, "fumetto", t)
                return
            }
        }
        handler.postDelayed(hideBubbleRunnable, 3000)
    }

    private fun hideBubble() {
        handler.removeCallbacks(hideBubbleRunnable)
        bubble?.let { b -> try { wm?.removeView(b) } catch (_: Throwable) { } }
        bubble = null
    }

    private fun roundButton(label: String, color: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 17f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            val s = dp(54)
            layoutParams = LinearLayout.LayoutParams(s, s).apply {
                setMargins(dp(4), dp(4), dp(4), dp(4))
            }
            setOnClickListener { onClick() }
        }

    private fun pill(label: String, color: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(4), dp(6), dp(4), dp(2)) }
            setOnClickListener { onClick() }
        }

    // ---------------------------------------------------------------- pannello flottante

    @SuppressLint("ClickableViewAccessibility")
    private fun showPanel() {
        val w = wm ?: return
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(32).toFloat()
                setColor(0xCC202124.toInt())
            }
        }
        val handle = TextView(this).apply {
            text = "⋮⋮"
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(30))
        }
        p.addView(handle)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        body.addView(roundButton("✂", 0xFF1E88E5.toInt()) { startLasso() })
        btnSave = roundButton("💾", 0xFF43A047.toInt()) { saveAll() }
        body.addView(btnSave)
        btnAuto = roundButton("▶", 0xFFF4511E.toInt()) {
            if (autoRunning) stopAuto("Interrotto") else startRegionSelect()
        }
        body.addView(btnAuto)
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(0xFFBDBDBD.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(34))
            setOnClickListener { hidePanel() }
        }
        body.addView(close)
        p.addView(body)
        panelBody = body
        body.visibility = if (Prefs.getInt(this, Prefs.KEY_PANEL_COLLAPSED, 0) == 1) View.GONE else View.VISIBLE

        val dm = resources.displayMetrics
        val lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = Prefs.getInt(this@CaptureService, Prefs.KEY_PANEL_X, dm.widthPixels - dp(76))
            y = Prefs.getInt(this@CaptureService, Prefs.KEY_PANEL_Y, dm.heightPixels / 3)
        }

        // ⋮⋮: trascina per spostare, tocca per ridurre/espandere il pannello
        handle.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f
            var sy = 0f
            var ox = 0
            var oy = 0
            var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                val l = panelLp ?: return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = e.rawX; sy = e.rawY; ox = l.x; oy = l.y
                        moved = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - sx
                        val dy = e.rawY - sy
                        if (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)) moved = true
                        if (moved) {
                            l.x = ox + dx.toInt()
                            l.y = oy + dy.toInt()
                            panel?.let { pv -> try { wm?.updateViewLayout(pv, l) } catch (_: Exception) { } }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            Prefs.setInt(this@CaptureService, Prefs.KEY_PANEL_X, l.x)
                            Prefs.setInt(this@CaptureService, Prefs.KEY_PANEL_Y, l.y)
                        } else {
                            toggleCollapsed()
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (moved) {
                            Prefs.setInt(this@CaptureService, Prefs.KEY_PANEL_X, l.x)
                            Prefs.setInt(this@CaptureService, Prefs.KEY_PANEL_Y, l.y)
                        }
                    }
                }
                return true
            }
        })

        try {
            w.addView(p, lp)
            panel = p
            panelLp = lp
            refreshBadge()
        } catch (e: Exception) {
            toast("Impossibile mostrare il pannello: ${e.message}")
        }
    }

    /** Aggiorna il numero di immagini in coda sul pulsante 💾. */
    fun refreshBadge() {
        handler.post {
            val n = Store.queueCount(this)
            btnSave?.text = if (n == 0) "💾" else "💾\n$n"
            btnSave?.textSize = if (n == 0) 17f else 13f
        }
    }

    private fun toggleCollapsed() {
        val body = panelBody ?: return
        val collapse = body.visibility == View.VISIBLE
        if (collapse && autoRunning) {
            toast("Lo sfoglia automatico è in corso: fermalo prima con ■")
            return
        }
        body.visibility = if (collapse) View.GONE else View.VISIBLE
        Prefs.setInt(this, Prefs.KEY_PANEL_COLLAPSED, if (collapse) 1 else 0)
    }

    fun isPanelShown(): Boolean = panel != null

    /** ✕ sul pannello: lo toglie dallo schermo. Ricompare aprendo l'app. */
    fun hidePanel() {
        if (autoRunning) {
            toast("Lo sfoglia automatico è in corso: fermalo prima con ■")
            return
        }
        if (busy) return
        Prefs.setInt(this, Prefs.KEY_PANEL_HIDDEN, 1)
        panel?.let { p -> try { wm?.removeView(p) } catch (_: Throwable) { } }
        panel = null
        panelBody = null
        btnSave = null
        btnAuto = null
        toast("Pannello nascosto: apri Atlante Cattura per farlo ricomparire")
    }

    fun showPanelAgain() {
        handler.post {
            Prefs.setInt(this, Prefs.KEY_PANEL_HIDDEN, 0)
            if (panel == null) showPanel()
        }
    }

    private fun setPanelVisible(visible: Boolean) {
        panel?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    // ---------------------------------------------------------------- screenshot

    private fun capture(attempt: Int = 0, cb: (Bitmap?) -> Unit) {
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        var out: Bitmap? = null
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                            out = hw?.copy(Bitmap.Config.ARGB_8888, true)
                            hw?.recycle()
                            if (out == null) Diag.log(this@CaptureService, "Screenshot: copia non riuscita")
                        } catch (t: Throwable) {
                            Diag.error(this@CaptureService, "screenshot", t)
                            out = null
                        } finally {
                            try { result.hardwareBuffer.close() } catch (_: Exception) { }
                        }
                        if (out != null) {
                            screenW = out.width
                            screenH = out.height
                        }
                        cb(out)
                    }

                    override fun onFailure(errorCode: Int) {
                        Diag.log(this@CaptureService, "Screenshot fallito, codice $errorCode (tentativo $attempt)")
                        if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && attempt < 5) {
                            handler.postDelayed({ capture(attempt + 1, cb) }, 400)
                        } else {
                            cb(null)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            Diag.error(this, "takeScreenshot", t)
            cb(null)
        }
    }

    /** Nasconde il pannello, aspetta che sparisca dallo schermo e fa lo screenshot. */
    private fun captureClean(cb: (Bitmap?) -> Unit) {
        hideBubble() // il fumetto non deve finire nello screenshot
        setPanelVisible(false)
        handler.postDelayed({ capture(0, cb) }, 180)
    }

    // ---------------------------------------------------------------- lazo

    private fun startLasso() {
        if (busy || autoRunning) return
        busy = true
        captureClean { bmp ->
            if (bmp == null) {
                setPanelVisible(true)
                busy = false
                toast("Screenshot non riuscito (alcune app lo bloccano)")
            } else {
                showSelection(bmp, regionMode = false)
            }
        }
    }

    private fun startRegionSelect() {
        if (busy || autoRunning) return
        busy = true
        captureClean { bmp ->
            if (bmp == null) {
                setPanelVisible(true)
                busy = false
                toast("Screenshot non riuscito")
            } else {
                showSelection(bmp, regionMode = true)
            }
        }
    }

    private fun showSelection(shot: Bitmap, regionMode: Boolean) {
        val w = wm
        if (w == null) {
            busy = false
            setPanelVisible(true)
            return
        }
        val root = FrameLayout(this)
        val canvasView = LassoCanvas(this, shot, regionMode)
        root.addView(
            canvasView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(0xE6202124.toInt())
            }
        }
        val hint = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        bar.addView(hint)
        bar.addView(row)
        val barLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = dp(48)
            topMargin = dp(48)
        }
        root.addView(bar, barLp)

        val updateHint: () -> Unit = {
            hint.text = if (regionMode) {
                if (canvasView.hasSelection()) "Area impostata. Apri la prima pagina e premi ▶ Avvia"
                else "Disegna l'area della pagina da salvare (vale per tutte le pagine)"
            } else {
                "Cerchia un'immagine con la S Pen · in coda: ${Store.queueCount(this)}"
            }
        }
        canvasView.onChange = updateHint
        updateHint()

        val moveBar = pill("⇅", 0xFF455A64.toInt()) {
            barLp.gravity = if ((barLp.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM)
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            else
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bar.layoutParams = barLp
        }

        if (!regionMode) {
            row.addView(pill("✕ Esci", 0xFF757575.toInt()) { closeSelection() })
            row.addView(pill("↶ Togli ultima", 0xFF8D6E63.toInt()) {
                Store.io.execute {
                    val ok = try { Store.removeLast(this) } catch (t: Throwable) { Diag.error(this, "togli ultima", t); false }
                    handler.post {
                        toast(if (ok) "Rimossa l'ultima dalla coda" else "La coda è vuota")
                        refreshBadge()
                        updateHint()
                    }
                }
            })
            row.addView(pill("+ Altra", 0xFF1E88E5.toInt()) {
                canvasView.commit()
                Diag.log(this, "+ Altra: ${canvasView.debugState()}")
                if (canvasView.hasSelection()) {
                    addSelection(canvasView, shot, hint, updateHint)
                    canvasView.reset()
                } else {
                    toast("Prima cerchia un'immagine")
                }
            })
            row.addView(pill("✓ Fatto", 0xFF43A047.toInt()) {
                canvasView.commit()
                Diag.log(this, "✓ Fatto: ${canvasView.debugState()}")
                if (canvasView.hasSelection()) {
                    addSelection(canvasView, shot, null, null)
                } else {
                    toast("Nessun lazo disegnato: non ho aggiunto niente")
                }
                closeSelection()
            })
        } else {
            row.addView(pill("✕ Annulla", 0xFF757575.toInt()) { closeSelection() })
            row.addView(pill("▭ Schermo intero", 0xFF455A64.toInt()) {
                closeSelection()
                startAuto(null)
            })
            row.addView(pill("▶ Avvia", 0xFFF4511E.toInt()) {
                canvasView.commit()
                val r = if (canvasView.hasSelection())
                    Imaging.boundsOf(canvasView.points, shot.width, shot.height) else null
                if (r == null) {
                    toast("Disegna l'area o scegli Schermo intero")
                } else {
                    closeSelection()
                    startAuto(r)
                }
            })
        }
        row.addView(moveBar)

        val lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
        try {
            w.addView(root, lp)
            overlay = root
        } catch (e: Exception) {
            busy = false
            setPanelVisible(true)
            toast("Errore: ${e.message}")
        }
    }

    private fun addSelection(c: LassoCanvas, shot: Bitmap, hint: TextView?, after: (() -> Unit)?) {
        val pts = ArrayList(c.points)
        val mode = Prefs.get(this, Prefs.KEY_MASK)
        var cropped: Bitmap? = null
        try {
            cropped = Imaging.crop(shot, pts, mode)
        } catch (t: Throwable) {
            Diag.error(this, "ritaglio col lazo (modo $mode)", t)
        }
        if (cropped == null) {
            // Ripiego: rettangolo intorno al lazo, senza maschera
            try {
                cropped = Imaging.crop(shot, pts, Prefs.MASK_RECT)
                if (cropped != null) Diag.log(this, "Usato il ritaglio rettangolare di riserva")
            } catch (t: Throwable) {
                Diag.error(this, "ritaglio rettangolare", t)
            }
        }
        val img = cropped
        if (img == null) {
            Diag.log(this, "Ritaglio nullo: punti=${pts.size}, screenshot ${shot.width}x${shot.height} ${shot.config}")
            toast("Selezione troppo piccola: riprova")
            return
        }
        hint?.text = "Salvo il ritaglio…"
        Store.io.execute {
            var ok = false
            try {
                ok = Store.addToQueue(this, img)
                Diag.log(this, "Aggiunto alla coda: ${img.width}x${img.height} → ${if (ok) "OK" else "FALLITO"}")
            } catch (t: Throwable) {
                Diag.error(this, "scrittura coda", t)
            }
            handler.post {
                // Con "+ Altra" il conteggio compare nella barra; il toast finirebbe nello screenshot dopo
                if (ok) { if (hint == null) toast("✓ In coda: ${Store.queueCount(this)}") }
                else toast("Errore nel salvare il ritaglio (vedi Diagnostica nell'app)")
                refreshBadge()
                after?.invoke()
            }
        }
    }

    private fun removeOverlay() {
        overlay?.let { o -> try { wm?.removeView(o) } catch (_: Exception) { } }
        overlay = null
    }

    private fun closeSelection() {
        removeOverlay()
        busy = false
        setPanelVisible(true)
    }

    private fun saveAll() {
        if (autoRunning) {
            toast("Ferma prima lo sfoglia automatico (■)")
            return
        }
        Diag.log(this, "💾 premuto, in coda: ${Store.queueCount(this)}")
        toast("Salvo…")
        Store.io.execute {
            val msg = try {
                Store.saveQueue(this).message
            } catch (t: Throwable) {
                Diag.error(this, "salvataggio coda", t)
                "Errore nel salvataggio (vedi Diagnostica)"
            }
            handler.post {
                refreshBadge()
                toast(msg)
            }
        }
    }

    // ---------------------------------------------------------------- sfoglia automatico

    private fun startAuto(region: Rect?) {
        autoRegion = region
        autoRunning = true
        autoGen++
        autoPage = 0
        autoSame = 0
        autoPrev = null
        autoFolder = Store.newFolder("Pagine_")
        autoUris = Collections.synchronizedList(ArrayList())
        autoFiles = Collections.synchronizedList(ArrayList())
        autoMode = Prefs.get(this, Prefs.KEY_AUTO_PDF)
        // "Solo PDF": le pagine vanno in una cartella privata dell'app, poi vengono cancellate
        autoTmp = if (autoMode == Prefs.AUTO_PDF_ONLY)
            File(filesDir, "pagine_tmp/" + autoFolder.substringAfterLast('/')).apply { mkdirs() }
        else null
        btnAuto?.text = "■"
        val gen = autoGen
        // Niente toast qui: finirebbe dentro il primo screenshot
        handler.postDelayed({ autoStep(gen) }, 700)
    }

    private fun stopAuto(msg: String?) {
        if (!autoRunning) return
        autoRunning = false
        autoGen++
        btnAuto?.text = "▶"
        btnAuto?.textSize = 17f
        setPanelVisible(true)
        val pages = autoPage
        val folder = autoFolder
        val uris = autoUris
        val files = autoFiles
        val mode = autoMode
        val tmp = autoTmp
        if (msg != null) {
            toast(
                when {
                    pages == 0 -> "$msg · nessuna pagina salvata"
                    mode == Prefs.AUTO_PDF_ONLY -> "$msg · $pages pagine catturate"
                    else -> "$msg · $pages pagine in ${Store.prettyFolder(folder)}"
                }
            )
        }
        if (pages == 0) {
            tmp?.deleteRecursively()
            return
        }
        if (mode == Prefs.AUTO_IMAGES) return

        // Stesso thread dei salvataggi: parte solo quando tutte le pagine sono state scritte
        Store.io.execute {
            val pdfName = folder.substringAfterLast('/') + ".pdf"
            var made = 0
            try {
                if (mode == Prefs.AUTO_PDF_ONLY) {
                    val list = synchronized(files) { ArrayList(files) }
                    handler.post { toast("Creo il PDF di ${list.size} pagine…") }
                    made = Store.savePdf(this, pdfName) { out ->
                        PdfMaker.write(out, list.size, { i -> PdfMaker.decodeFile(list[i]) }, null)
                    }.first
                } else {
                    val list = synchronized(uris) { ArrayList(uris) }
                    handler.post { toast("Creo il PDF di ${list.size} pagine…") }
                    made = Store.savePdf(this, pdfName) { out ->
                        PdfMaker.write(out, list.size, { i -> PdfMaker.decodeUri(this, list[i]) }, null)
                    }.first
                }
            } catch (t: Throwable) {
                Diag.error(this, "PDF sfoglia automatico", t)
            }

            var rescued = 0
            if (mode == Prefs.AUTO_PDF_ONLY) {
                if (made > 0) {
                    tmp?.deleteRecursively()
                } else {
                    // Il PDF non è riuscito: non perdo le pagine, le metto nella Galleria
                    val list = synchronized(files) { ArrayList(files) }
                    list.forEachIndexed { i, f ->
                        val ok = try {
                            Store.saveJpegFile(this, f, String.format(Locale.US, "pagina_%03d.jpg", i + 1), folder)
                        } catch (t: Throwable) {
                            Diag.error(this, "recupero pagina ${i + 1}", t)
                            false
                        }
                        if (ok) rescued++
                    }
                    if (rescued == list.size) tmp?.deleteRecursively()
                }
            }

            handler.post {
                toast(
                    when {
                        made > 0 -> "PDF pronto: Download/Atlante/$pdfName ($made pagine)"
                        rescued > 0 -> "PDF non creato: $rescued pagine salvate come immagini in ${Store.prettyFolder(folder)}"
                        else -> "PDF non creato (vedi Diagnostica)"
                    }
                )
            }
        }
    }

    private fun autoStep(gen: Int) {
        if (!autoRunning || gen != autoGen) return
        captureClean { bmp ->
            setPanelVisible(true)
            if (!autoRunning || gen != autoGen) return@captureClean
            if (bmp == null) {
                stopAuto("Screenshot non riuscito")
                return@captureClean
            }
            val region = autoRegion
            val prepared: Pair<Bitmap, IntArray> = try {
                val cut = if (region != null) Imaging.cropRect(bmp, region) else bmp
                Pair(cut, Imaging.signature(cut))
            } catch (t: Throwable) {
                Diag.error(this, "sfoglia automatico", t)
                stopAuto("Errore nel ritaglio della pagina")
                return@captureClean
            }
            val img = prepared.first
            val sig = prepared.second
            val prev = autoPrev
            if (prev != null && Imaging.similar(prev, sig)) {
                // La pagina non è cambiata: riprovo a scorrere una volta, poi mi fermo
                autoSame++
                if (autoSame >= 2) {
                    stopAuto("Fine del documento")
                    return@captureClean
                }
            } else {
                autoSame = 0
                autoPrev = sig
                autoPage++
                val n = autoPage
                val folder = autoFolder
                val uris = autoUris
                val files = autoFiles
                val tmp = autoTmp
                btnAuto?.text = "■\n$n"
                btnAuto?.textSize = 13f
                Store.io.execute {
                    val name = String.format(Locale.US, "pagina_%03d.jpg", n)
                    if (tmp != null) {
                        val f = File(tmp, name)
                        val ok = try {
                            FileOutputStream(f).use { img.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                        } catch (t: Throwable) {
                            Diag.error(this, "pagina $n (temporanea)", t)
                            false
                        }
                        if (ok) files.add(f) else Diag.log(this, "Pagina $n non salvata")
                    } else {
                        val uri = try {
                            Store.saveBitmapUri(this, img, name, folder, true)
                        } catch (t: Throwable) {
                            Diag.error(this, "salvataggio pagina $n", t)
                            null
                        }
                        if (uri != null) uris.add(uri) else Diag.log(this, "Pagina $n non salvata")
                    }
                }
                val max = Prefs.get(this, Prefs.KEY_MAX_PAGES)
                if (max in 1..autoPage) {
                    stopAuto("Completato")
                    return@captureClean
                }
            }
            val delay = Prefs.get(this, Prefs.KEY_DELAY).coerceIn(300, 20000).toLong()
            doScroll {
                handler.postDelayed({ autoStep(gen) }, delay)
            }
        }
    }

    private fun doScroll(done: () -> Unit) {
        val mode = Prefs.get(this, Prefs.KEY_SCROLL)
        if (mode == Prefs.SCROLL_PAGE && scrollByNode()) {
            done()
            return
        }
        val sw = if (screenW > 0) screenW else resources.displayMetrics.widthPixels
        val sh = if (screenH > 0) screenH else resources.displayMetrics.heightPixels
        val r = autoRegion ?: Rect(0, 0, sw, sh)
        val pct = Prefs.get(this, Prefs.KEY_PCT).coerceIn(10, 90) / 100f
        val cx = r.exactCenterX()
        val cy = r.exactCenterY()
        val sx: Float
        val sy: Float
        val ex: Float
        val ey: Float
        if (mode == Prefs.SCROLL_LEFT) {
            val d = r.width() * pct
            sx = cx + d / 2; ex = cx - d / 2; sy = cy; ey = cy
        } else {
            val d = r.height() * pct
            sy = cy + d / 2; ey = cy - d / 2; sx = cx; ex = cx
        }
        swipe(
            sx.coerceIn(2f, sw - 3f), sy.coerceIn(2f, sh - 3f),
            ex.coerceIn(2f, sw - 3f), ey.coerceIn(2f, sh - 3f),
            done
        )
    }

    /**
     * Trascinamento lento + dito fermo alla fine: così la pagina non "scivola"
     * oltre (niente effetto fling) e lo scorrimento è prevedibile.
     */
    private fun swipe(sx: Float, sy: Float, ex: Float, ey: Float, done: () -> Unit) {
        val p1 = Path().apply { moveTo(sx, sy); lineTo(ex, ey) }
        val s1 = GestureDescription.StrokeDescription(p1, 0L, 700L, true)
        val g1 = GestureDescription.Builder().addStroke(s1).build()
        val ok = dispatchGesture(g1, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                val p2 = Path().apply { moveTo(ex, ey); lineTo(ex, ey + 1f) }
                val s2 = s1.continueStroke(p2, 0L, 300L, false)
                val g2 = GestureDescription.Builder().addStroke(s2).build()
                val ok2 = dispatchGesture(g2, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) { done() }
                    override fun onCancelled(gestureDescription: GestureDescription?) { done() }
                }, null)
                if (!ok2) done()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) { done() }
        }, null)
        if (!ok) done()
    }

    /** "Pagina giù" tramite accessibilità sul riquadro scorrevole più grande. */
    private fun scrollByNode(): Boolean {
        val root = rootInActiveWindow ?: return false
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        val rect = Rect()
        var visited = 0
        while (queue.isNotEmpty() && visited < 3000) {
            val n = queue.removeFirst()
            visited++
            if (n.isScrollable) {
                n.getBoundsInScreen(rect)
                val area = rect.width() * rect.height()
                if (area > bestArea) {
                    bestArea = area
                    best = n
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.addLast(it) }
            }
        }
        val node = best ?: return false
        val pageDown = AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN
        if (node.actionList.contains(pageDown) && node.performAction(pageDown.id)) return true
        return node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }
}
