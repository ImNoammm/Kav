package uk.noammm.kav.map

import android.hardware.HardwareBuffer

// The engine's calls (src/api.rs). "Draw thread": the one that has the map's GL context, and no other. The rest go from any thread, and
// those that change something give the change's number, which the first frame that shows it names (frame's SEEN).
internal object Native {
    init { System.loadLibrary("kavmap") }

    // Gives one of assets/map's files by its path there, or null; called on the engine's own threads.
    fun interface Files { fun read(path: String): ByteArray? }

    // A piece of the map file over the network: exactly these bytes (HTTP 206), fewer only at the file's end; null or a throw when they didn't
    // come. It waits for them, on up to six threads of the engine's own, and gives up by itself in under a minute.
    fun interface Pieces { fun get(at: Long, len: Int): ByteArray? }

    // wake.run() asks for a frame, from any thread. budget: the bytes of tiles kept on the GPU.
    @JvmStatic external fun create(wake: Runnable, budget: Int): Long
    // Draw thread, a context current: the first, or a new one after the old was lost.
    @JvmStatic external fun start(map: Long, files: Files): Boolean
    // Draw thread: draws the frame seen at ns. into: BITS (AGAIN, WHOLE, FLYING, WANTS), SEEN, TILES, BYTES, FAILED, WAIT. False when it broke for good.
    @JvmStatic external fun frame(map: Long, ns: Long, into: LongArray): Boolean
    @JvmStatic external fun retry(map: Long): Long
    // Draw thread, its context still there or gone. Calls after it do nothing.
    @JvmStatic external fun close(map: Long)

    // What went wrong, or null. pieces: read over the network, file then being only its name.
    @JvmStatic external fun look(map: Long, json: String, file: String, pieces: Pieces?): String?
    // x, y, zoom, bearing, tilt, width, height, anchor x, anchor y, density
    @JvmStatic external fun camera(map: Long, to: DoubleArray): Long
    // to: a camera, then the middle x, y, the width and the height of the part of the view that shows the map. ms: 0 for as long as it takes.
    @JvmStatic external fun fly(map: Long, to: DoubleArray, ms: Int, pace: Float): Long
    @JvmStatic external fun stop(map: Long): Long
    @JvmStatic external fun current(map: Long, into: DoubleArray)
    // Cameras of a flight, evenly in time, and at the end its seconds.
    @JvmStatic external fun way(from: DoubleArray, to: DoubleArray, ms: Int, count: Int): DoubleArray?

    // From on to off, what changes comes to the map in one frame; one inside another counts as the outer one.
    @JvmStatic external fun hold(map: Long, on: Boolean)
    @JvmStatic external fun roads(map: Long, points: DoubleArray, counts: IntArray)
    @JvmStatic external fun lines(map: Long, group: Int, points: DoubleArray, each: IntArray, sizes: FloatArray, ids: Array<String?>, ms: Int, after: Boolean): Long
    @JvmStatic external fun dots(map: Long, group: Int, places: DoubleArray, each: IntArray, sizes: FloatArray, ids: Array<String?>, ms: Int): Long
    @JvmStatic external fun marks(map: Long, group: Int, places: DoubleArray, flags: IntArray, sizes: FloatArray, icons: Array<String?>, ids: Array<String?>, ms: Int, after: Boolean): Long
    @JvmStatic external fun areas(map: Long, group: Int, points: DoubleArray, each: IntArray, ids: Array<String?>): Long
    @JvmStatic external fun top(map: Long, group: Int, ids: Array<String?>): Long
    @JvmStatic external fun cut(map: Long, group: Int, id: String, from: Double, to: Double, ms: Int): Long
    @JvmStatic external fun turn(map: Long, group: Int, id: String, rotation: Float): Long
    @JvmStatic external fun glide(map: Long, group: Int, id: String, path: DoubleArray, ms: Int): Long
    @JvmStatic external fun route(map: Long, how: Int, ms: Int): Long
    @JvmStatic external fun opacity(map: Long, group: Int, a: Float, ms: Int): Long
    @JvmStatic external fun swell(map: Long, group: Int, by: Float): Long
    @JvmStatic external fun pulse(map: Long, group: Int, on: Boolean): Long
    @JvmStatic external fun calm(map: Long, on: Boolean): Long
    @JvmStatic external fun dropImage(map: Long, name: String): Long
    @JvmStatic external fun image(map: Long, name: String, width: Int, height: Int, rgba: ByteArray): Long
    // 13 numbers a pane, as glass.cpp takes them: left, top, right, bottom, corner, tint (red, green, blue, alpha), saturation, density, alpha, id.
    @JvmStatic external fun glass(map: Long, panes: FloatArray): Long
    // The map under those panes, without their glass, and the answer once it's there (MapStyle.GlassLayer).
    @JvmStatic external fun askBare(map: Long): Long
    @JvmStatic external fun bare(map: Long): IntArray?
    // Draw thread, its context current. Each frame from now on also goes, a quarter as wide and as high and blurred, into the next of these
    // buffers that keep (a bit each) leaves free (width x height, null for no more); then the newest one the GPU is done with since the last
    // time asked, NO_PICTURE for none, and MORE with it while another is on its way.
    @JvmStatic external fun share(map: Long, buffers: Array<HardwareBuffer>?, width: Int, height: Int): Boolean
    @JvmStatic external fun keep(map: Long, busy: Int)
    @JvmStatic external fun shared(map: Long): Int
    // The picture tiles to fetch, soonest first, each as "number address"; null when the list is the one given last.
    @JvmStatic external fun wants(map: Long): Array<String>?
    // rgba: as a Bitmap has it (premultiplied); null when there is no such picture.
    @JvmStatic external fun picture(map: Long, number: Long, width: Int, height: Int, rgba: ByteArray?): Long
    @JvmStatic external fun buildings(map: Long, on: Boolean): Long
    @JvmStatic external fun foreign(map: Long, before: Int, layer: Long): Long
    // Any thread.
    @JvmStatic external fun hit(map: Long, x: Float, y: Float, reach: Float, from: Int, to: Int): Array<String>?

    const val AGAIN = 1L
    const val WHOLE = 2L
    const val FLYING = 4L
    const val WANTS = 8L
    const val BITS = 0
    const val SEEN = 1
    const val TILES = 2
    const val BYTES = 3
    const val FAILED = 4
    // Nanoseconds until it wants its next frame, when not at once; 0 for none.
    const val WAIT = 5

    const val NO_PICTURE = 0xff
    const val MORE = 0x100
}
