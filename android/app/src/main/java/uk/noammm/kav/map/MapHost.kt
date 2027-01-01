package uk.noammm.kav.map

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// What a MapHost draws. All of it on the map's own thread, with its GL context current.
interface MapDraw {
    // A new context: the first one, or one after Android took the last away with everything in it.
    fun begin()
    // One frame of w x h pixels, seen at this time (System.nanoTime's clock). Whether another is wanted right after it.
    fun frame(seenAt: Long, w: Int, h: Int): Boolean
    // The map is closed: once, its context still there or gone already.
    fun end()
    // This phone gives no context of OpenGL ES 3, or none that lasts a frame: nothing will be drawn. Told once.
    fun refused()
}

// The map's place on the screen: a surface under Kav's window, seen through the hole a SurfaceView makes, so a frame of the
// map goes straight to the display and the window isn't drawn again for it.
//
// From Android 10 on the map doesn't draw on the SurfaceView's own surface but on one of its own hung under it. Two things
// come of that. The window's syncs (the small window, focus, a rotation) hold the SurfaceView's frames back on newer
// Androids until the whole window is ready, and a map stopped in its swap froze Kav on Android 17; no sync ever asks this
// surface for a frame. And it stays the map's as the SurfaceView's comes and goes (another page, the background): hung
// under the next one, the last picture is there at once. So the main thread never waits for the map's; only on Android 8
// and 9, where the surface dies as surfaceDestroyed returns, does it wait, a second at most.
@SuppressLint("ViewConstructor")
class MapHost(context: Context, draw: MapDraw) : SurfaceView(context), SurfaceHolder.Callback2 {
    private val thread = HandlerThread("KavMap", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val screen = MapScreen(draw, Handler(thread.looper))
    private val main = Handler(Looper.getMainLooper())

    // The map's own surface (OWN) and what is drawn on, on the main thread.
    private var layer: SurfaceControl? = null
    private var drawnOn: Surface? = null
    private var gone = false
    private val letGo = Runnable { dropSurface() }

    init { holder.addCallback(this) }

    // Asks for a frame, from any thread.
    fun wake() = screen.wake()

    // Made ready before it is on the screen, at the size it will have there: what it will show is read and handed to the GPU.
    fun ahead(w: Int, h: Int) = screen.post { screen.ahead(w, h) }
    // Whether the frame being drawn is one of those; asked on the draw thread.
    internal val early get() = screen.early

    // The most frames a second it draws, 0 for as many as the display shows.
    fun maxFps(most: Int) = screen.post { screen.most = most }

    // Behind something that hides it whole it keeps its picture and draws nothing.
    fun pause() = screen.post { screen.paused = true }
    fun resume() = screen.post { screen.paused = false; screen.tick() }

    // As if Android had taken the GL context away, for a test: it can't be made to.
    internal fun loseContext() = screen.post { screen.loseContext() }

    // The map as it is now, scaled into the picture, for what can't see through the hole (a page fading, glass). done, on
    // the main thread, is told whether there was a map to copy. Asked on the draw thread: a frame is told of before it's
    // swapped in, and asked between the two the copy was of the frame before it, maybe in the other look.
    fun still(into: Bitmap, done: (Boolean) -> Unit) {
        val from = drawnOn?.takeIf { it.isValid } ?: return done(false)
        screen.post {
            try { PixelCopy.request(from, null, into, { done(it == PixelCopy.SUCCESS) }, main) } catch (_: IllegalArgumentException) { main.post { done(false) } }
        }
    }

    // For good. The view is of no use after it.
    fun destroy() {
        if (gone) return
        dropSurface()
        gone = true
        holder.removeCallback(this)
        screen.post { screen.close(); thread.quitSafely() }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        main.removeCallbacks(letGo)
        val best = display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 60f
        screen.post { screen.best = best }
        if (OWN) hang() else drawnOn = holder.surface
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val to = drawnOn ?: return
        if (OWN) layer?.let { resize(it, width, height) }
        screen.post { screen.show(to, width, height) }
    }

    // The window waits for this before it shows the hole, and a sync of the window before it goes on: always answered.
    override fun surfaceRedrawNeededAsync(holder: SurfaceHolder, drawingFinished: Runnable) = screen.post { screen.drawNow(); drawingFinished.run() }
    @Deprecated("") override fun surfaceRedrawNeeded(holder: SurfaceHolder) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (OWN) {
            // Its layer goes off the screen with the SurfaceView's, in step with the window: taken off here, the hole of the
            // window's last picture showed black until the next.
            screen.post { screen.shown = false }
            // Its buffers are some 30 MB: kept over a change of pages, not in the background.
            main.postDelayed(letGo, KEEP_MS)
        } else {
            drawnOn = null
            val left = CountDownLatch(1)
            screen.post { screen.leave(); left.countDown() }
            left.await(1, TimeUnit.SECONDS)
        }
    }

    @RequiresApi(29)
    private fun hang() {
        val under = surfaceControl ?: return
        val at = holder.surfaceFrame
        val own = layer ?: SurfaceControl.Builder().setName("Kav map").setOpaque(true)
            .setBufferSize(at.width().coerceAtLeast(1), at.height().coerceAtLeast(1)).build().also { layer = it; drawnOn = Surface(it) }
        // With the window's next picture, which shows the hole it's seen through. Not closed here: Android 13 reads it only as
        // it draws that picture, and crashed on a closed one.
        SurfaceControl.Transaction().let {
            it.reparent(own, under).setLayer(own, 1).setVisibility(own, true)
            if (Build.VERSION.SDK_INT < 33 || rootSurfaceControl?.applyTransactionOnDraw(it) != true) it.apply()
        }
    }

    @RequiresApi(29)
    private fun unhang(own: SurfaceControl) = SurfaceControl.Transaction().use { it.reparent(own, null).apply() }

    @RequiresApi(29)
    private fun resize(own: SurfaceControl, w: Int, h: Int) = SurfaceControl.Transaction().use { it.setBufferSize(own, w, h).apply() }

    private fun dropSurface() {
        main.removeCallbacks(letGo)
        val (own, to) = layer to drawnOn
        layer = null
        drawnOn = null
        screen.post {
            screen.leave()
            if (OWN && own != null) { unhang(own); to?.release(); own.release() }
        }
    }

    private companion object {
        val OWN = Build.VERSION.SDK_INT >= 29
        const val KEEP_MS = 5_000L
    }
}

private const val MOVE_NS = 50_000_000L

// The map's thread's side: its GL context, the surface it draws on, and when it draws.
private class MapScreen(private val draw: MapDraw, private val hand: Handler) {
    var most = 0
    // The display's highest rate.
    var best = 60f
    var paused = false
    // Whether what it draws on is on the screen now.
    var shown = false
    // Not there yet, but made ready for it (ahead): its frames go to a pixel nobody sees.
    var early = false
        private set

    private var egl: Egl? = null
    private var refused = false
    // How often in a row it was lost before a frame was there, and when the first time was.
    private var losses = 0
    private var lostAt = 0L
    private var to: Surface? = null
    private var w = 0
    private var h = 0
    private val asked = AtomicBoolean(false)
    private var ticking = false
    // Something to draw at the next tick, and whether the last frame wanted another.
    private var due = false
    private var moving = false
    private var lastAt = 0L
    private var voted = 0f

    fun post(what: () -> Unit) { hand.post(what) }

    fun wake() { if (!asked.getAndSet(true)) hand.post { tick() } }

    fun show(surface: Surface, width: Int, height: Int) {
        if (surface !== to) { egl?.leave(); to = surface; voted = 0f }
        // One its page hasn't laid out has nothing to show yet.
        if (width <= 1 || height <= 1) return
        w = width; h = height
        shown = true
        early = false
        tick()
    }

    fun ahead(width: Int, height: Int) {
        if (shown) return
        w = width; h = height
        early = true
        paused = false
        tick()
    }

    fun leave() {
        egl?.leave()
        to = null
        shown = false
    }

    fun close() {
        draw.end()
        egl?.close()
        egl = null
    }

    // The next frame of the display's clock, if there's something to draw and somewhere to draw it.
    fun tick() { due = true; next() }

    private fun next() {
        if (ticking || paused || !(early || shown && to != null) || w <= 0 || h <= 0) return
        ticking = true
        if (Build.VERSION.SDK_INT >= 33) Choreographer.getInstance().postVsyncCallback { onTick(it.preferredFrameTimeline.expectedPresentationTimeNanos) }
        else Choreographer.getInstance().postFrameCallback { onTick(it) }
    }

    private fun onTick(seenAt: Long) {
        ticking = false
        if (paused || !shown && !early) return
        // A cap leaves out whole frames of the display, so what's left comes evenly.
        if (most > 0 && seenAt - lastAt < 1_000_000_000L / most - 2_000_000L) { next(); return }
        // In a move the next tick is asked for before this frame is drawn: asked for after, a frame that ends just past a tick
        // would miss it, and the map would come at half the display's rate. The app's own moves (a finger, a followed ride) are ones as
        // well: they show only by one frame soon after another, so a few ticks go by with nothing to draw once they end.
        if (moving || seenAt - lastAt < MOVE_NS) next()
        if (due) frame(seenAt)
    }

    // Outside the clock: the window waits for a picture at its new size. The first picture of all takes longer, and nothing
    // waits for it: until it's there the page covers the map.
    fun drawNow() { if (!paused && shown && lastAt != 0L) frame(maxOf(System.nanoTime(), lastAt + 1)) }

    private fun frame(seenAt: Long) {
        val surface = if (early) null else to?.takeIf { it.isValid } ?: return
        // Before the frame: what asks for another while it's drawn is heard.
        asked.set(false)
        due = false
        lastAt = seenAt
        if (refused) return
        val e = egl ?: Egl.open()?.also { egl = it } ?: run { refused = true; draw.refused(); return }
        if (surface == null) e.off() else if (!e.on(surface)) { lost(e); return }
        if (e.fresh) { e.fresh = false; draw.begin() }
        val (dw, dh) = if (surface == null) w to h else e.size()
        // A buffer taken before the surface changed size is still the old size; the next one is right.
        val again = draw.frame(seenAt, dw, dh) || dw != w || dh != h
        if (surface != null && !e.swap()) { lost(e); return }
        losses = 0
        moving = again
        if (surface != null) vote(surface, again)
        if (again || asked.get()) tick()
    }

    // Android took the context (the graphics driver reset, another app's crash) or the surface: a new one, and all again.
    private fun lost(e: Egl) {
        Log.w("KavMap", "the map's surface or context was lost: ${e.error}")
        if (e.error == EGL14.EGL_BAD_SURFACE || e.error == EGL14.EGL_BAD_NATIVE_WINDOW) e.leave() else { e.close(); egl = null }
        // Two seconds without a frame: it won't come. A few tries at least, each a whole new context, which takes a slow phone long.
        val now = SystemClock.uptimeMillis()
        if (losses++ == 0) lostAt = now
        if (losses < 5 || now - lostAt < 2000) hand.postDelayed({ tick() }, 50) else { refused = true; draw.refused() }
    }

    fun loseContext() { egl?.close(); egl = null; tick() }

    // The display's highest rate from a move's first frame; left to itself Android sees only after a while that it's needed.
    private fun vote(surface: Surface, moving: Boolean) {
        if (Build.VERSION.SDK_INT < 30) return
        val rate = if (!moving) 0f else if (most > 0) most.toFloat() else best
        if (rate == voted) return
        voted = rate
        // Only a wish: Android 11 to 14 throw a plain RuntimeException when the system doesn't take it.
        try { surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT) } catch (_: RuntimeException) {}
    }
}

// The thinnest EGL there is: one context (GLES 3, stencil and depth), one window surface, and a pixel of its own to stay on
// between two of them, so what is let go of meanwhile still has its context.
private class Egl private constructor(private val display: EGLDisplay, private val config: EGLConfig, private val context: EGLContext, private val pixel: EGLSurface) {
    var fresh = true
    var error = EGL14.EGL_SUCCESS
        private set
    private var window: EGLSurface? = null
    private var on: Surface? = null
    private val got = IntArray(1)

    // Its context on this surface; false if that can't be.
    fun on(surface: Surface): Boolean {
        if (window != null && on === surface) return true
        leave()
        window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)?.takeIf { it != EGL14.EGL_NO_SURFACE }
        on = surface
        val w = window
        return w != null && EGL14.eglMakeCurrent(display, w, w, context) || run { error = EGL14.eglGetError(); false }
    }

    // Its context on its own pixel.
    fun off() { if (fresh || window != null) leave() }

    fun size(): Pair<Int, Int> = query(EGL14.EGL_WIDTH) to query(EGL14.EGL_HEIGHT)
    private fun query(what: Int): Int { EGL14.eglQuerySurface(display, window, what, got, 0); return got[0] }

    fun swap(): Boolean = EGL14.eglSwapBuffers(display, window) || run { error = EGL14.eglGetError(); false }

    fun leave() {
        EGL14.eglMakeCurrent(display, pixel, pixel, context)
        window?.let { EGL14.eglDestroySurface(display, it) }
        window = null; on = null
    }

    fun close() {
        leave()
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, pixel)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }

    companion object {
        fun open(): Egl? {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
            for (depth in intArrayOf(24, 16)) {
                val wish = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_DEPTH_SIZE, depth, EGL14.EGL_STENCIL_SIZE, 8, EGL14.EGL_NONE)
                val found = arrayOfNulls<EGLConfig>(1)
                val count = IntArray(1)
                if (!EGL14.eglChooseConfig(display, wish, 0, found, 0, 1, count, 0) || count[0] < 1) continue
                val config = found[0] ?: continue
                val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
                if (context == null || context == EGL14.EGL_NO_CONTEXT) continue
                return Egl(display, config, context, EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0))
            }
            Log.w("KavMap", "no OpenGL ES 3 context: ${EGL14.eglGetError()}")
            return null
        }
    }
}
