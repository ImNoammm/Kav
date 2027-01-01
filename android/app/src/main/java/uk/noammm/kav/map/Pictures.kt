package uk.noammm.kav.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.nio.ByteBuffer

// Fetches and decodes the picture tiles (satellite, GovMap) the engine wants, soonest first, and hands them over. It has no threads
// until a map first wants one. fetch: a file by its address, null when there is none, or it throws and is asked again a little
// later for as long as it is still wanted. give: a number's pixels, or null.
internal class Pictures(private val fetch: (String) -> ByteArray?, private val give: (Long, Int, Int, ByteArray?) -> Unit) {
    private class Want(val number: Long, val url: String) { var busy = false; var tries = 0; var notBefore = 0L }

    private val lock = Object()
    private var wants = emptyList<Want>()
    // Answered, and still on the engine's last list.
    private val done = HashSet<Long>()
    private var threads = 0
    private var closed = false

    // Draw thread. What isn't on the new list isn't begun any more; what is being fetched for nothing is thrown away by the engine.
    fun want(list: Array<String>) = synchronized(lock) {
        val had = wants.associateBy { it.number }
        val all = list.map { s -> val n = s.substringBefore(' ').toLong(); had[n] ?: Want(n, s.substringAfter(' ')) }
        done.retainAll(all.mapTo(HashSet()) { it.number })
        wants = all.filter { it.number !in done }
        while (threads < THREADS && threads < wants.size && !closed) Thread(::work, "kavmap-picture-${threads++}").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 2 }.start()
        lock.notifyAll()
    }

    // The network is back: what failed is asked for now.
    fun retry() = synchronized(lock) { for (w in wants) { w.notBefore = 0; w.tries = 0 }; lock.notifyAll() }

    fun close() = synchronized(lock) { closed = true; wants = emptyList(); lock.notifyAll() }

    private fun work() {
        while (true) {
            val w = next() ?: return
            val bytes = runCatching { fetch(w.url) }
            // Its number is answered once: with pixels, or with none when it isn't there or isn't a picture.
            if (bytes.isSuccess) runCatching { decode(bytes.getOrNull()) }.getOrNull().let { b -> give(w.number, b?.width ?: 0, b?.height ?: 0, b?.let(::pixels)) }
            synchronized(lock) {
                if (bytes.isSuccess) { wants = wants - w; done += w.number }
                else { w.busy = false; w.notBefore = System.nanoTime() + (1_000_000_000L shl minOf(w.tries++, 5)) }
            }
        }
    }

    // Waits for one that may be begun; null when the map has ended.
    private fun next(): Want? = synchronized(lock) {
        while (!closed) {
            val now = System.nanoTime()
            val free = wants.filter { !it.busy }
            free.firstOrNull { it.notBefore == 0L || it.notBefore <= now }?.let { it.busy = true; return it }
            lock.wait(if (free.isEmpty()) 0 else maxOf(1, (free.minOf { it.notBefore } - now) / 1_000_000))
        }
        null
    }

    private fun decode(bytes: ByteArray?): Bitmap? = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false }) }

    private fun pixels(b: Bitmap) = ByteArray(b.width * b.height * 4).also { b.copyPixelsToBuffer(ByteBuffer.wrap(it)); b.recycle() }

    private companion object { const val THREADS = 6 }
}
