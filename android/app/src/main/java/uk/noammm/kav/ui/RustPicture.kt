package uk.noammm.kav.ui

import android.content.Context
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import uk.noammm.kav.data.GovMapTiles
import uk.noammm.kav.map.Native
import uk.noammm.kav.map.Pictures
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

// A still picture of a map by Kav's own engine, drawn off the screen, as MapSnapshotter makes MapLibre's: the view's pixels,
// scale of them to a dp. Null where it couldn't be had within wait ms.
internal suspend fun rustPicture(ctx: Context, json: String, view: RustView, scale: Float, wait: Long): Bitmap? = withContext(Dispatchers.IO) {
    val (w, h) = view.w.toInt() to view.h.toInt()
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)
    val found = arrayOfNulls<EGLConfig>(1)
    EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
        EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 16, EGL14.EGL_STENCIL_SIZE, 8,
        EGL14.EGL_NONE), 0, found, 0, 1, IntArray(1), 0)
    val config = found[0] ?: return@withContext null
    val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
    val on = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
    try {
        if (!EGL14.eglMakeCurrent(display, on, on, context)) null else draw(ctx, json, view, w, h, scale, System.nanoTime() + wait * 1_000_000) { isActive }
    } finally {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, on)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}

private fun draw(ctx: Context, json: String, view: RustView, w: Int, h: Int, scale: Float, until: Long, wanted: () -> Boolean): Bitmap? {
    val woken = Semaphore(0)
    val map = Native.create({ woken.release() }, 32 shl 20)
    val pictures = Pictures({ GovMapTiles.picture(ctx.applicationContext, it) }) { number, pw, ph, rgba -> Native.picture(map, number, pw, ph, rgba) }
    try {
        MapEngine.starting(ctx)
        val started = Native.start(map) { path ->
            runCatching { if (path.startsWith("/")) File(path).readBytes() else ctx.assets.open("map/$path").use { it.readBytes() } }.getOrNull()
        }
        if (!started) return null
        val at = mapAt(json).orEmpty()
        Native.look(map, json, at, if (at.startsWith("http")) Native.Pieces { from, len -> GovMapTiles.piece(ctx, at, from, len) } else null)?.let { return null }
        Native.camera(map, doubleArrayOf(view.x, view.y, view.zoom, view.bearing, view.tilt, w.toDouble(), h.toDouble(),
            view.anchor.x.toDouble(), view.anchor.y.toDouble(), scale.toDouble()))
        val said = LongArray(6)
        // Whole, and what fades in all there. Nobody sees it fade: once its tiles are in, the map's clock runs ahead.
        var ahead = 0L
        while (wanted() && System.nanoTime() < until) {
            woken.drainPermits()
            if (!Native.frame(map, System.nanoTime() + ahead, said)) return null
            MapEngine.drew(ctx)
            val bits = said[Native.BITS]
            if (bits and Native.WANTS != 0L) Native.wants(map)?.let { pictures.want(it) }
            val whole = bits and Native.WHOLE != 0L
            val again = bits and Native.AGAIN != 0L
            if (whole && !again) return pixels(w, h)
            if (whole) ahead += 50_000_000
            woken.tryAcquire(if (whole) 2 else if (again) 16 else 100, TimeUnit.MILLISECONDS)
        }
        return null
    } finally {
        pictures.close()
        Native.close(map)
    }
}

// What was just drawn, its top row first.
private fun pixels(w: Int, h: Int): Bitmap {
    val row = w * 4
    val read = ByteBuffer.allocateDirect(row * h)
    GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, read)
    val all = ByteArray(row * h)
    for (y in 0 until h) { read.position((h - 1 - y) * row); read.get(all, y * row, row) }
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(all)) }
}

// Where a style has its map file: a path on the phone, or an address it's read from a piece at a time. A map of pictures alone has none.
internal fun mapAt(json: String): String? {
    val sources = org.json.JSONObject(json).optJSONObject("sources") ?: return null
    return sources.keys().asSequence().map { sources.getJSONObject(it).optString("url") }.firstOrNull { it.startsWith("pmtiles://") }
        ?.removePrefix("pmtiles://")?.removePrefix("file://")
}
