package it.atlante.cattura

import android.content.Context

object Prefs {
    private const val NAME = "atlante"

    // Cosa fare fuori dal lazo
    const val KEY_MASK = "mask"
    const val MASK_WHITE = 0
    const val MASK_TRANSPARENT = 1
    const val MASK_RECT = 2

    // Sfoglia automatico
    const val KEY_MAX_PAGES = "max_pages"
    const val KEY_DELAY = "delay_ms"
    const val KEY_SCROLL = "scroll_mode"
    const val KEY_PCT = "scroll_pct"
    const val SCROLL_UP = 0
    const val SCROLL_LEFT = 1
    const val SCROLL_PAGE = 2

    // Cosa produce 💾 per la coda
    const val KEY_QUEUE_FORMAT = "queue_format"
    const val FORMAT_IMAGES = 0
    const val FORMAT_PDF = 1
    const val FORMAT_BOTH = 2

    // Sfoglia automatico: cosa salvare
    const val KEY_AUTO_PDF = "auto_pdf"
    const val AUTO_IMAGES = 0
    const val AUTO_BOTH = 1
    const val AUTO_PDF_ONLY = 2

    // Importa PDF
    const val KEY_PDF_WIDTH = "pdf_width"

    // Posizione del pannello flottante
    const val KEY_PANEL_X = "panel_x"
    const val KEY_PANEL_Y = "panel_y"
    const val KEY_PANEL_HIDDEN = "panel_hidden"
    const val KEY_PANEL_COLLAPSED = "panel_collapsed"

    fun getInt(ctx: Context, key: String, def: Int): Int =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getInt(key, def)

    fun setInt(ctx: Context, key: String, value: Int) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putInt(key, value).apply()
    }

    fun defaultFor(key: String): Int = when (key) {
        KEY_MASK -> MASK_WHITE
        KEY_MAX_PAGES -> 0
        KEY_DELAY -> 1500
        KEY_SCROLL -> SCROLL_UP
        KEY_PCT -> 60
        KEY_PDF_WIDTH -> 2000
        KEY_QUEUE_FORMAT -> FORMAT_BOTH
        KEY_AUTO_PDF -> 1
        else -> 0
    }

    fun get(ctx: Context, key: String): Int = getInt(ctx, key, defaultFor(key))
}
