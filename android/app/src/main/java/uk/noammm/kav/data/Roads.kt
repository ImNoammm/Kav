package uk.noammm.kav.data

import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

// The answers about routes' roads (KavLive.Server.shape), kept on the phone as they came, one file a server and route, so
// a road seen before is there at once in a later run too. The MOST asked for last are kept.
internal class Roads(private val dir: File) {
    class Kept(val body: String, val old: Boolean)

    private fun file(server: String, route: Int) = File(dir, "${TimetableStore.sha256(server.toByteArray()).take(12)}-$route")

    // old: from before the last night, to be asked for again: the server's roads are made anew each night, each day's own.
    fun read(server: String, route: Int, now: Long = System.currentTimeMillis()): Kept? = runCatching {
        val f = file(server, route)
        if (f.lastModified() == 0L) null else Kept(f.readText(), old(server, route, now))
    }.getOrNull()

    // Whether the one kept is, false with none.
    fun old(server: String, route: Int, now: Long = System.currentTimeMillis()): Boolean {
        val at = file(server, route).lastModified()
        return at != 0L && at !in madeAnew(now)..now
    }

    fun write(server: String, route: Int, body: String, old: Boolean = false) {
        runCatching {
            dir.mkdirs()
            val f = file(server, route)
            val part = File.createTempFile("part", null, dir)
            part.writeText(body)
            if (old) part.setLastModified(System.currentTimeMillis() - DAY_MS)
            if (!part.renameTo(f)) part.delete()
            val all = dir.listFiles().orEmpty()
            if (all.size > MOST + SPARE) all.sortedByDescending { it.lastModified() }.drop(MOST).forEach { it.delete() }
        }
    }

    companion object {
        const val MOST = 400
        private const val SPARE = 50
        const val DAY_MS = 24 * 60 * 60 * 1000L

        // When the server last had a new day's roads: 01:30 (server/live.py, shapes_last()).
        internal fun madeAnew(now: Long): Long = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Jerusalem")).apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, 1); set(java.util.Calendar.MINUTE, 30); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis > now) add(java.util.Calendar.DATE, -1)
        }.timeInMillis
    }
}

// One question at a time for each key: whoever asks while it's being asked gets that answer.
internal class Once<K, V> {
    private val asking = HashMap<K, FutureTask<V>>()

    fun ask(key: K, question: () -> V): V {
        var mine = false
        val task = synchronized(asking) { asking.getOrPut(key) { mine = true; FutureTask(question) } }
        if (mine) try { task.run() } finally { synchronized(asking) { asking.remove(key) } }
        return try { task.get() } catch (e: ExecutionException) { throw e.cause ?: e }
    }
}

// A small request asked a second time, beside the first, once that has gone afterMs without an answer or was cut off: a
// connection kept open can be dead without the phone knowing, and waiting on it costs its whole timeout. The first answer
// counts; the other try ends by itself.
internal object Twice {
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "kav-twice").apply { isDaemon = true } }

    fun <T> ask(afterMs: Long = 1_200, again: (Throwable) -> Boolean, question: () -> T): T {
        fun start() = CompletableFuture.supplyAsync({ runCatching(question) }, threads)
        val first = start()
        val soon = try { first.get(afterMs, TimeUnit.MILLISECONDS) } catch (e: TimeoutException) { null }
        if (soon != null && (soon.isSuccess || !again(soon.exceptionOrNull()!!))) return soon.getOrThrow()
        val second = start()
        if (soon != null) return second.get().getOrThrow()
        val answer = CompletableFuture.anyOf(first, second).get() as Result<*>
        @Suppress("UNCHECKED_CAST")
        return (if (answer.isSuccess) answer else if (first.isDone && first.get().isFailure) second.get() else first.get()).getOrThrow() as T
    }
}
