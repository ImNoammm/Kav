package uk.noammm.kav.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.hardware.HardwareBuffer
import android.os.Build
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import androidx.core.os.HandlerCompat
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

// Kav's own map, as a view. World places are Mercator 0..1 (MapPoint), the zoom is Kav's (256 real pixels x 2^zoom to the world), and
// everything but the view itself may be called from any thread: it is a command for the next frame. What changes something gives
// the change's number; the first frame that shows it names that number or a higher one (Frame.seen).
class RustMap(context: Context, budget: Int = 96 shl 20) : FrameLayout(context) {
    data class Camera(val x: Double, val y: Double, val zoom: Double, val bearing: Double = 0.0, val tilt: Double = 0.0)
    // A move of the app's own, as it goes on from the frame at to the frame until (frame times, ns). camera is asked on the map's
    // thread, with the place on the view it turns about.
    class Ahead(val at: Long, val until: Long, val camera: (Long) -> Pair<Camera, Pair<Float, Float>>)
    // id: the same thing from one hand-over to the next. fades: comes and goes with a fade.
    // leg, onWay: for a route that draws itself (hold).
    class Line(val points: DoubleArray, val color: Int, val width: Float, val casing: Float = 0f, val casingColor: Int = 0,
        val dash: Float = 0f, val space: Float = 0f, val fades: Boolean = false, val id: String? = null, val leg: Int = -1)
    class Dot(val x: Double, val y: Double, val radius: Float, val color: Int, val ring: Float = 0f, val ringColor: Int = 0, val id: String? = null, val onWay: Boolean = false)
    class Mark(val x: Double, val y: Double, val icon: String, val rotation: Float = 0f, val turns: Boolean = false, val bottom: Boolean = false,
        val dx: Float = 0f, val dy: Float = 0f, val alpha: Float = 1f, val id: String? = null, val scale: Float = 1f, val onWay: Boolean = false)
    // points around it, once; outline 0 for none.
    class Area(val points: DoubleArray, val color: Int, val outline: Int = 0, val id: String? = null)

    // whole: all the camera sees is there. failed: how many tiles of it couldn't be read. took: nanoseconds on the draw thread.
    // early: it was made ready, not on the screen (ahead).
    class Frame(val at: Long, val took: Long, val whole: Boolean, val again: Boolean, val flying: Boolean, val seen: Long, val tiles: Int, val bytes: Long, val failed: Int, val early: Boolean = false)

    // Gives a picture tile's file by its address, on threads of the map's own. null: there is none. It throws when it couldn't be
    // had just now, and is asked again. Kav's client says who is asking (GovMapTiles) and keeps what it fetched.
    @Volatile var fetch: ((String) -> ByteArray?)? = null

    // Told after each frame, on the draw thread.
    @Volatile var onFrame: ((Frame) -> Unit)? = null
    // Told on the draw thread just before anything of the engine's runs there.
    @Volatile var onStart: (() -> Unit)? = null
    // Told once, on the main thread, when this phone can't draw it: another map has to.
    @Volatile var onRefused: (() -> Unit)? = null

    // Told on the main thread as there's a new picture of the map for the glass in Kav's window (src/draw/share.rs). While it is set the map makes
    // one with every frame.
    @Volatile var onPicture: (() -> Unit)? = null
        set(v) { field = v; host.wake() }

    private val density = resources.displayMetrics.density
    private val map: Long = Native.create({ host.wake() }, budget)
    private val pictures = Pictures({ url -> (fetch ?: throw IOException("no fetch"))(url) }) { number, w, h, rgba -> Native.picture(map, number, w, h, rgba) }

    // Its letters and small pictures: assets/map's, by a whole path the phone's files, or by an address over the network (OpenFreeMap's).
    private val files = Native.Files { path ->
        runCatching {
            if (path.startsWith("/")) File(path).readBytes() else if (path.startsWith("http")) fetch?.invoke(path)
            else context.applicationContext.assets.open("map/$path").use { it.readBytes() }
        }.getOrNull()
    }

    // The draw thread's side.
    private val draw = object : MapDraw {
        private val said = LongArray(6)
        private val later by lazy { Handler(Looper.myLooper()!!) }
        private val wake = Runnable { host.wake() }
        private var works = false
        // Told at once, also while the window waits for its next frame.
        private val main = HandlerCompat.createAsync(Looper.getMainLooper())
        // Not by the view's own post, which waits while the view is in no window.
        private fun refuse() { works = false; main.post { onRefused?.invoke(); onRefused = null } }

        // Its pictures (onPicture), and how large they are.
        @Volatile var pictured: Ring<HardwareBuffer>? = null
            private set
        private var size = 0 to 0
        private val told = AtomicBoolean()
        private val tell = Runnable { told.set(false); onPicture?.invoke() }
        // Whether another is on its way.
        private fun look(ring: Ring<HardwareBuffer>): Boolean {
            val n = Native.shared(map)
            if (ring.came(n and Native.NO_PICTURE) && told.compareAndSet(false, true)) main.post(tell)
            return n and Native.MORE != 0
        }
        private val done = object : Runnable { override fun run() { if (works && pictured?.let(::look) == true) later.postDelayed(this, 1) } }
        private fun share(w: Int, h: Int) {
            val now = if (Build.VERSION.SDK_INT >= 29 && onPicture != null) (w + 3) / 4 to (h + 3) / 4 else 0 to 0
            if (now == size) return
            size = now
            val old = pictured
            val new = if (now.first == 0) emptyList() else runCatching {
                List(6) { HardwareBuffer.create(now.first, now.second, HardwareBuffer.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT) }
            }.getOrDefault(emptyList())
            val shares = Native.share(map, new.takeIf { it.isNotEmpty() }?.toTypedArray(), now.first, now.second)
            pictured = if (shares && new.isNotEmpty()) Ring(new) else null
            old?.end { it.close() }
            if (!shares) new.forEach { it.close() }
        }

        override fun begin() { size = 0 to 0; onStart?.invoke(); works = runCatching { Native.start(map, files) }.getOrDefault(false); if (!works) refuse() }
        override fun frame(seenAt: Long, w: Int, h: Int): Boolean {
            if (!works) return false
            val began = System.nanoTime()
            val goes = goOn(seenAt)
            if (!host.early) share(w, h)
            // Here too: with one frame right after the other `done` never gets its turn.
            pictured?.let { look(it); Native.keep(map, it.busy()) }
            if (!Native.frame(map, seenAt, said)) { refuse(); return false }
            if (pictured != null) { later.removeCallbacks(done); later.postDelayed(done, 2) }
            val bits = said[Native.BITS]
            val again = bits and Native.AGAIN != 0L
            if (bits and Native.WANTS != 0L) Native.wants(map)?.let { pictures.want(it) }
            seen = said[Native.SEEN]
            if (said[Native.WAIT] > 0) { later.removeCallbacks(wake); later.postDelayed(wake, said[Native.WAIT] / 1_000_000) }
            if (seen >= flown) flying = bits and Native.FLYING != 0L
            onFrame?.invoke(Frame(seenAt, System.nanoTime() - began, bits and Native.WHOLE != 0L, again, bits and Native.FLYING != 0L,
                said[Native.SEEN], said[Native.TILES].toInt(), said[Native.BYTES], said[Native.FAILED].toInt(), host.early))
            return again || goes
        }
        override fun end() { Native.close(map); pictures.close() }
        override fun refused() = refuse()
    }
    val host: MapHost = MapHost(context, draw).also { addView(it) }
    // The newest of those pictures, drawn straight from the GPU; null when it was given already.
    fun picture(): Bitmap? = if (Build.VERSION.SDK_INT >= 29) draw.pictured?.take { Bitmap.wrapHardwareBuffer(it, null) } else null
    // The place on the view the camera turns about, in pixels; the middle until it is set.
    private var anchor: Pair<Float, Float>? = null
    // Where the app last sent the camera; null once a flight was stopped on the way.
    private var last: Camera? = null
    @Volatile var seen = 0L
        private set
    // From the moment a flight is asked for until the frame it ends with (flown: that change's number).
    @Volatile var flying = false
        private set
    @Volatile private var flown = 0L

    // A flight goes on to where it was going, at its speed.
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); (last ?: current()).takeIf { it.zoom > 0 }?.let { if (flying) fly(it) else camera(it) } }

    // The size it will have on a page that hasn't laid it out yet: its tiles and names for where it looks are there when it comes
    // on the screen. Told before the camera.
    private var willBe = 0 to 0
    private val out get() = host.width == 0 && willBe.first > 0
    fun ahead(w: Int, h: Int) { if (host.width == 0) { willBe = w to h; host.ahead(w, h) } }

    private fun numbers(c: Camera) = doubleArrayOf(c.x, c.y, c.zoom, c.bearing, c.tilt, (if (out) willBe.first else width).toDouble(), (if (out) willBe.second else height).toDouble(),
        anchorX.toDouble(), anchorY.toDouble(), density.toDouble())

    // What went wrong, or null. Reads the style where it is called: not on the main thread.
    fun look(json: String, tiles: File): String? = Native.look(map, json, tiles.path, null)
    // The same while the file isn't on the phone: its pieces as they are needed. get gives these bytes of it, on threads of the map's own,
    // and null when they didn't come; address names the file. look() with the file goes over to it, this map staying until that one is there.
    fun look(json: String, address: String, get: (at: Long, len: Int) -> ByteArray?): String? = Native.look(map, json, address) { at, len -> get(at, len) }

    fun anchor(x: Float, y: Float) { anchor = x to y }
    // ahead: the move this is a moment of. Opening a card keeps the main thread busy for up to a tenth of a second, and the map stood
    // still for as long and then jumped: it goes on along the move by itself now, until it's told of another place.
    fun camera(c: Camera, ahead: Ahead? = null): Long {
        last = c
        val n = numbers(c)
        return synchronized(way) { way.ahead = ahead; way.screen = n; Native.camera(map, n) }
    }
    private class Way { var ahead: Ahead? = null; var screen = DoubleArray(0); val clock = AheadClock() }
    private val way = Way()
    // On the map's thread, before each of its frames. True while there's more of the move to come.
    private fun goOn(seenAt: Long): Boolean = synchronized(way) {
        val a = way.ahead ?: run { way.clock.rest(); return false }
        val t = way.clock.at(a.at, seenAt).coerceAtMost(a.until)
        val (c, about) = a.camera(t)
        Native.camera(map, way.screen.copyOf().also {
            it[0] = c.x; it[1] = c.y; it[2] = c.zoom; it[3] = c.bearing; it[4] = c.tilt
            it[7] = about.first.toDouble(); it[8] = about.second.toDouble()
        })
        t < a.until
    }
    // The part of the view that shows the map, between the bars and the cards over it: a flight is laid through its middle.
    var room: RectF? = null
    // One movement there, out only as far as both places need; one asked for on the way takes over at the speed it has. ms: 0 for
    // as long as the way asks for.
    // about: the place on the view a zoom goes about instead, which stays under the finger.
    fun fly(to: Camera, ms: Int = 0): Long = fly(to, ms, null)
    fun fly(to: Camera, ms: Int, about: Pair<Float, Float>?): Long {
        last = to
        val at = middle(room, width, height)
        if (about != null) { at[0] = about.first.toDouble(); at[1] = about.second.toDouble() }
        flying = true
        return Native.fly(map, numbers(to) + at, ms, pace()).also { flown = it }
    }
    // The phone's animation speed setting: 0 for none (ValueAnimator says it only from Android 13 on).
    fun pace(): Float = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    fun stop(): Long { if (flying) last = null; return Native.stop(map) }
    // Where the map is: as last put there, or in a flight as the last frame had it.
    fun current(): Camera = last?.takeIf { !flying } ?: DoubleArray(10).let { Native.current(map, it); Camera(it[0], it[1], it[2], it[3], it[4]) }

    // Each of these hands its group over whole; what comes and goes fades for so many ms, and only what is new reaches the GPU.
    // Groups are painted from the lowest up. after: the old ones go before the new ones come.
    fun lines(group: Int, lines: List<Line>, ms: Int = 0, after: Boolean = false) = Native.lines(map, group, joined(lines.map { it.points }),
        lines.flatMap { listOf(it.points.size / 2, it.color, it.casingColor, if (it.fades) 1 else 0, it.leg) }.toIntArray(),
        lines.flatMap { listOf(it.width, it.casing, it.dash, it.space) }.toFloatArray(), Array(lines.size) { lines[it].id }, ms, after)
    fun dots(group: Int, dots: List<Dot>, ms: Int = 0) = Native.dots(map, group, dots.flatMap { listOf(it.x, it.y) }.toDoubleArray(),
        dots.flatMap { listOf(it.color, it.ringColor, if (it.onWay) 1 else 0) }.toIntArray(),
        dots.flatMap { listOf(it.radius, it.ring) }.toFloatArray(), Array(dots.size) { dots[it].id }, ms)
    fun marks(group: Int, marks: List<Mark>, ms: Int = 0, after: Boolean = false) = Native.marks(map, group, marks.flatMap { listOf(it.x, it.y) }.toDoubleArray(),
        IntArray(marks.size) { (if (marks[it].turns) 1 else 0) or (if (marks[it].bottom) 2 else 0) or (if (marks[it].onWay) 4 else 0) },
        marks.flatMap { listOf(it.rotation, it.dx, it.dy, it.alpha, it.scale) }.toFloatArray(), Array(marks.size) { marks[it].icon }, Array(marks.size) { marks[it].id }, ms, after)
    fun areas(group: Int, areas: List<Area>) = Native.areas(map, group, joined(areas.map { it.points }),
        areas.flatMap { listOf(it.points.size / 2, it.color, it.outline) }.toIntArray(), Array(areas.size) { areas[it].id })
    // These lines of the group over its others, the last one topmost.
    fun top(group: Int, ids: List<String>) = Native.top(map, group, Array(ids.size) { ids[it] })
    // Only this part of a line shows, in shares of its length (the part driven); it gets there in so many ms.
    fun cut(group: Int, id: String, from: Double, to: Double, ms: Int = 0) = Native.cut(map, group, id, from, to, ms)
    fun turn(group: Int, id: String, rotation: Float) = Native.turn(map, group, id, rotation)
    // A dot or mark along a path (x, y, ..) from where it is drawn now. Called before the hand-over that has it in its new place.
    fun glide(group: Int, id: String, path: DoubleArray, ms: Int) = Native.glide(map, group, id, path, ms)
    // A route that draws itself: its roads in the order they are travelled, then its lines (leg), dots and marks (onWay), then draw().
    // Whatever is held shows nothing until then; whole() has all of it there at once.
    fun hold(way: List<DoubleArray>) { Native.roads(map, joined(way), IntArray(way.size) { way[it].size / 2 }); Native.route(map, 0, 0) }
    fun draw(ms: Int = 700) = Native.route(map, 1, ms)
    fun whole() = Native.route(map, 2, 0)
    fun opacity(group: Int, a: Float, ms: Int = 0) = Native.opacity(map, group, a, ms)
    fun swell(group: Int, by: Float) = Native.swell(map, group, by)
    // Its dots breathe as halos do, by the engine's own clock; calm: none does (animations off, power saver).
    fun pulse(group: Int, on: Boolean) = Native.pulse(map, group, on)
    fun calm(on: Boolean) = Native.calm(map, on)
    fun dropImage(name: String) = Native.dropImage(map, name)
    fun image(name: String, b: Bitmap): Long {
        val argb = if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
        val bytes = ByteArray(argb.width * argb.height * 4)
        argb.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
        return Native.image(map, name, argb.width, argb.height, bytes)
    }
    fun buildings(on: Boolean) = Native.buildings(map, on)
    fun glass(panes: FloatArray) = Native.glass(map, panes)
    fun askBare() = Native.askBare(map)
    fun bare() = Native.bare(map)
    // A native layer (draw/custom.rs' Foreign) drawn before the first group from this number on; 0 takes it away.
    fun foreign(before: Int, layer: Long) = Native.foreign(map, before, layer)
    // All that what() changes in one frame: one that goes from one group to another is never in neither.
    inline fun atOnce(what: () -> Unit) { hold(true); try { what() } finally { hold(false) } }
    @PublishedApi internal fun hold(on: Boolean) = Native.hold(map, on)
    fun retry(): Long { pictures.retry(); return Native.retry(map) }
    val tall get() = height.toFloat()
    val anchorX get() = anchor?.first ?: (width / 2f)
    val anchorY get() = anchor?.second ?: (height / 2f)
    fun pause() = host.pause()
    fun resume() = host.resume()
    fun close() = host.destroy()

    companion object {
        private fun joined(all: List<DoubleArray>) = DoubleArray(all.sumOf { it.size }).also { to -> var at = 0; for (a in all) { a.copyInto(to, at); at += a.size } }

        private fun middle(r: RectF?, w: Int, h: Int) = r?.let { doubleArrayOf(it.centerX().toDouble(), it.centerY().toDouble(), it.width().toDouble(), it.height().toDouble()) }
            ?: doubleArrayOf(w / 2.0, h / 2.0, w.toDouble(), h.toDouble())

        // A flight as so many cameras and its milliseconds: to play in another map.
        fun way(from: Camera, to: Camera, room: RectF?, w: Int, h: Int, density: Float, ms: Int, count: Int): Pair<List<Camera>, Double> {
            fun n(c: Camera) = doubleArrayOf(c.x, c.y, c.zoom, c.bearing, c.tilt, w.toDouble(), h.toDouble(), w / 2.0, h / 2.0, density.toDouble())
            val all = Native.way(n(from), n(to) + middle(room, w, h), ms, count) ?: return listOf(to, to) to 1.0
            return List(all.size / 10) { Camera(all[it * 10], all[it * 10 + 1], all[it * 10 + 2], all[it * 10 + 3], all[it * 10 + 4]) } to all.last() * 1000
        }

    }
}

// The time a move is shown at, on the app's clock, in each of the map's frames: the display's own steps from the first one on, and
// never behind what the app has got to.
internal class AheadClock {
    private var behind = 0L
    private var on = false
    fun at(sent: Long, seenAt: Long): Long {
        if (!on || seenAt - behind < sent) behind = seenAt - sent
        on = true
        return seenAt - behind
    }
    fun rest() { on = false }
}
