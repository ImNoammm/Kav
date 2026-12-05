package uk.noammm.kav.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uk.noammm.kav.ui.T
import uk.noammm.kav.ui.megabytes
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

// A map's files on the phone, fetched once from Kav's GitHub releases. Each file is checked against the SHA-256 Kav was
// built with before anything reads it, a download stopped half way goes on from where it got to, and every map type
// drawn from the same files shares the pack, its one download and its state (MapPacks). A download that fails tries
// again by itself, after a pause that grows with each failure or at once when the network comes back.
class MapPack(
    val id: String,
    // Its folder in the app's files.
    private val folder: String,
    val parts: List<Part>,
) {
    // A file kept as it comes, or a .tar.gz unpacked into a folder named after it.
    class Part(val name: String, val url: String, val bytes: Long, val sha256: String) {
        val unpacked: Boolean get() = name.endsWith(".tar.gz")
        val kept: String get() = name.removeSuffix(".tar.gz")
    }

    sealed interface State {
        data object Missing : State
        data class Downloading(val progress: Float) : State
        data class Failed(val why: Why) : State
        data object Ready : State
    }

    // Why a download failed, put in words in the language shown at the time it's read (text).
    sealed interface Why {
        data object Connection : Why
        data object Space : Why
        // The whole file came, and its hash wasn't the one Kav was built with: it was thrown away.
        data object NotTheFile : Why
        data object NotKept : Why
        data class Http(val code: Int) : Why
        // The connection dropped after this many MB.
        data class Cut(val mb: Long) : Why

        fun text(): String = when (this) {
            Connection -> T("Check the connection and try again.", "בדקו את החיבור ונסו שוב.")
            Space -> T("There isn't enough space on the phone. Free some and try again.", "אין מספיק מקום בטלפון. פנו מקום ונסו שוב.")
            NotTheFile -> T("The download wasn't the file Kav expects, so it was thrown away. Try again.",
                "ההורדה לא הייתה הקובץ שKav מצפה לו, ולכן נמחקה. נסו שוב.")
            NotKept -> T("Could not keep the download", "לא ניתן היה לשמור את ההורדה")
            is Http -> T("Download HTTP $code", "הורדה נכשלה, שגיאת HTTP $code")
            is Cut -> T("Interrupted at $mb\u00A0MB, try again", "ההורדה נקטעה אחרי ${megabytes(mb)}, נסו שוב")
        }
    }

    var state by mutableStateOf<State>(State.Missing)
        private set

    val bytes: Long = parts.sumOf { it.bytes }
    private var job: Job? = null

    fun dir(files: File) = File(files, folder)

    fun file(files: File, part: Part) = File(dir(files), part.kept)

    // A file gets its name only once its hash matched (or, kept from before 3.4, its size did), and a folder only once
    // all of it was unpacked.
    fun has(files: File, part: Part): Boolean {
        val kept = file(files, part)
        return if (part.unpacked) File(kept, DONE).let { it.isFile && it.readText() == part.sha256 }
        else kept.length() == part.bytes
    }

    fun onPhone(files: File) = parts.all { has(files, it) }

    fun refresh(files: File) {
        if (state !is State.Downloading) state = if (onPhone(files)) State.Ready else State.Missing
    }

    // The rider asked for it (Settings): it goes on over mobile data too, and a file that failed its check is tried again.
    @Volatile private var asked = false
    // Whether the network is metered now, for a download the rider didn't ask for: it waits for one that isn't.
    @Volatile private var metered: () -> Boolean = { false }
    // Downloads thrown away for their hash in this run of Kav. After BAD_FILES it rests until Kav starts again.
    @Volatile private var badFiles = 0
    // Ends a pause between tries early.
    private val wake = Channel<Unit>(Channel.CONFLATED)
    internal var firstPauseMs = FIRST_PAUSE_MS

    // The rider's Download: now, on any network.
    fun download(files: File) {
        asked = true
        badFiles = 0
        start(files)
    }

    // By itself, on a network that isn't metered (MapFile.fetch): as Kav opens, and again whenever the network changes.
    // One already going takes it as a sign the network is back, and tries again at once.
    fun fetchByItself(files: File, metered: () -> Boolean) {
        this.metered = metered
        start(files)
    }

    // The rider doesn't keep it (MapFile.keep): a download going stops, and what's on the phone of it goes, the file and
    // a download stopped half way, so its space is free at once.
    @Volatile private var stopped = false

    fun remove(files: File) {
        synchronized(this) {
            stopped = true
            asked = false
            badFiles = 0
            job?.cancel()
        }
        MapPacks.scope.launch {
            // After a download going lets go of the file, at its next piece.
            synchronized(fetching) {
                if (!stopped) return@launch
                dir(files).deleteRecursively()
            }
            state = if (onPhone(files)) State.Ready else State.Missing
        }
    }

    private fun start(files: File) = synchronized(this) {
        stopped = false
        if (job?.isActive == true) { wake.trySend(Unit); return@synchronized }
        if (onPhone(files)) { state = State.Ready; return@synchronized }
        if (!asked && (metered() || badFiles >= BAD_FILES)) return@synchronized
        job = MapPacks.scope.launch { keepTrying(files) }
    }

    private suspend fun keepTrying(files: File) {
        var failures = 0
        while (true) {
            state = State.Downloading(0f)
            val failed = try {
                fetchAll(files)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            if (stopped) { state = State.Missing; return }
            if (failed == null) { state = State.Ready; return }
            // Mobile data came in place of Wi-Fi: what came stays, for the next network that isn't metered.
            if (failed is Paused) { state = State.Missing; return }
            android.util.Log.e("KavMap", "$id download failed", failed)
            val why = why(failed)
            state = State.Failed(why)
            // Kav's file isn't what's there: it rests, Failed, until Kav starts again or the rider taps again.
            if (why == Why.NotTheFile && ++badFiles >= BAD_FILES) { asked = false; return }
            // Only a change that comes during the pause ends it: the network's first word as Kav opens comes while
            // the first try is going.
            wake.tryReceive()
            withTimeoutOrNull(pause(++failures, firstPauseMs)) { wake.receive() }
            if (!asked && metered()) { state = State.Missing; return }
        }
    }

    // The background check's turn (Checks): one go, on this thread, unless a download is going already.
    fun fetchOnce(files: File, metered: () -> Boolean) {
        synchronized(this) {
            if (job?.isActive == true || onPhone(files) || metered() || badFiles >= BAD_FILES) return
            stopped = false
            this.metered = metered
        }
        try {
            fetchAll(files)
            state = State.Ready
        } catch (e: Exception) {
            android.util.Log.w("KavMap", "$id background download", e)
            state = if (onPhone(files)) State.Ready else State.Missing
        }
    }

    // One at a time: Kav's own tries and the background check's go would otherwise write the same file together, and
    // the second finds what the first brought.
    private val fetching = Any()

    private fun fetchAll(files: File) = synchronized(fetching) {
        var done = 0L
        for (part in parts) {
            if (stopped) throw Paused()
            if (!has(files, part)) fetch(files, part) { got ->
                if (stopped || !asked && metered()) throw Paused()
                state = State.Downloading(((done + got).toFloat() / bytes).coerceIn(0f, 1f))
            }
            done += part.bytes
        }
    }

    private fun fetch(files: File, part: Part, progress: (Long) -> Unit) {
        val dir = dir(files).apply { mkdirs() }
        val download = File(dir, part.name + PART)
        if (download.length() > part.bytes) download.delete()
        val have = if (download.length() >= part.bytes) download.length() else try {
            get(part, download, progress)
        } catch (e: Said) {
            throw e
        } catch (e: Paused) {
            throw e
        } catch (e: IOException) {
            // The connection dropped: what came stays, and the next try goes on from there.
            if (download.length() == 0L) throw e
            download.length()
        }
        if (have != part.bytes) throw Said(Why.Cut(have shr 20))
        place(dir, part, download)
    }

    // Asks for the rest of the file from what's there already, following GitHub's redirect to its storage by hand so
    // each hop asks for the same range.
    private fun get(part: Part, into: File, progress: (Long) -> Unit): Long {
        var have = into.length()
        var at = part.url
        var c = open(at, have)
        var hops = 0
        while (c.responseCode in 300..399 && hops++ < 5) {
            val next = c.getHeaderField("Location") ?: break
            c.disconnect()
            at = URL(URL(at), next).toString()
            c = open(at, have)
        }
        when (c.responseCode) {
            200 -> have = 0
            206 -> {}
            416 -> { c.disconnect(); return into.length() }
            else -> { c.disconnect(); throw Said(Why.Http(c.responseCode)) }
        }
        try {
            c.inputStream.use { input ->
                FileOutputStream(into, have > 0).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        have += n
                        progress(have)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        return into.length()
    }

    private fun open(url: String, from: Long) = (RiderProxy.open(URL(url)) as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "Kav")
        if (from > 0) setRequestProperty("Range", "bytes=$from-")
    }

    // A failure Kav knows the reason for; what the system throws is in English (why).
    private class Said(val why: Why) : IOException(why.toString())
    // A download the rider didn't ask for, stopped as the network became metered, or one the rider no longer keeps.
    private class Paused : IOException("metered")

    companion object {
        const val PART = ".part"
        const val UNPACKING = ".unpacking"
        // Written into a folder once all of it is unpacked, with the hash of what it came from.
        const val DONE = ".kav-unpacked"

        // Files thrown away for their hash before a download the rider didn't ask for rests until Kav starts again.
        const val BAD_FILES = 3
        const val FIRST_PAUSE_MS = 30_000L
        private const val LONGEST_PAUSE_MS = 30 * 60_000L

        // The pause after the nth failure in a row: 30 s, then twice as long each time, at most half an hour.
        internal fun pause(failures: Int, first: Long = FIRST_PAUSE_MS): Long =
            (first shl (failures - 1).coerceIn(0, 10)).coerceAtMost(LONGEST_PAUSE_MS)

        // Why a download failed: Kav's own reason when it knows it, otherwise what most likely went wrong, in place of
        // the system's English.
        internal fun why(e: Exception): Why = when {
            e is Said -> e.why
            generateSequence<Throwable>(e) { it.cause }.any { t -> t.message?.let { "ENOSPC" in it || "No space left" in it } == true } -> Why.Space
            else -> Why.Connection
        }

        // A whole download gets its file's name, or is unpacked into its folder, only if its hash is the one Kav was
        // built with: a file changed on the way or at its source is thrown away unread.
        internal fun place(dir: File, part: Part, download: File) {
            if (!sha256(download).equals(part.sha256, ignoreCase = true)) {
                download.delete()
                throw Said(Why.NotTheFile)
            }
            val kept = File(dir, part.kept)
            if (part.unpacked) {
                val temp = File(dir, part.kept + UNPACKING)
                temp.deleteRecursively()
                TarGz.unpack(download, temp)
                File(temp, DONE).writeText(part.sha256)
                kept.deleteRecursively()
                if (!temp.renameTo(kept)) throw Said(Why.NotKept)
                download.delete()
            } else if (!download.renameTo(kept)) throw Said(Why.NotKept)
        }

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

// Kav's map packs. The standard map is the same file every version with the offline map downloaded to files/map from
// the map-1 release, so a phone that has it keeps it and downloads nothing more. OpenFreeMap's tiles, fonts and sprite come
// from the maps-1 release (tools/map_packs.py builds them).
object MapPacks {
    private const val RELEASES = "https://github.com/${Updates.OWNER}/${Updates.REPO}/releases/download"

    val STANDARD = MapPack("standard", "map", listOf(
        MapPack.Part("israel.pmtiles", "$RELEASES/map-1/israel.pmtiles", 185_001_087L,
            "a13b4b6ccf8fdf7d98d678debb9067aa724aa8d2d3bcd38882be5b335dee78e6"),
    ))

    val OPENFREEMAP = MapPack("openfreemap", "openfreemap", listOf(
        MapPack.Part("openfreemap-israel.pmtiles", "$RELEASES/maps-1/openfreemap-israel.pmtiles", 104_694_611L,
            "d5c0d6206298ce6c9b097a823d57b3d056ea2d86c0f7d052432c34bfe2a73cd7"),
        MapPack.Part("openfreemap-assets.tar.gz", "$RELEASES/maps-1/openfreemap-assets.tar.gz", 1_918_472L,
            "91cd75b1b7db2bf43a42adaf6db1761613e2bb668a80768e1aed58dcc348c8f1"),
    ))

    val all = listOf(STANDARD, OPENFREEMAP)

    // Where Kav's own map is read from, a piece at a time as it's looked at, until its file is on the phone. Whoever
    // serves it sees which pieces a phone asks for: roughly where its rider is looking.
    private val ONLINE = STANDARD.parts[0].url

    // Kav's own map for MapLibre: the file on the phone, or the same file where it's kept.
    internal fun tiles(files: File): String =
        if (STANDARD.onPhone(files)) "pmtiles://file://" + STANDARD.file(files, STANDARD.parts[0]).absolutePath
        else "pmtiles://$ONLINE"

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(files: File) {
        for (p in all) p.refresh(files)
        scope.launch { tidy(files) }
    }

    // What earlier versions left: satellite tiles an older version kept, PR 71's test builds' mappacks/ (packs in another
    // layout, and folders of downloads cut short), and an unpacking cut short. Downloads stopped half way stay, to go
    // on from where they got to.
    internal fun tidy(files: File) {
        File(files, "tiles-esri").deleteRecursively()
        File(files, "mappacks").deleteRecursively()
        for (p in all) for (part in p.parts) File(p.dir(files), part.kept + MapPack.UNPACKING).deleteRecursively()
    }
}

// A .tar.gz unpacked into a new folder, file by file: only plain files and folders, each of them inside it. Anything
// else (a link, a name from the root, a "..") stops it before it's written.
internal object TarGz {
    fun unpack(archive: File, into: File) {
        into.mkdirs()
        val root = into.canonicalFile
        GZIPInputStream(archive.inputStream().buffered(1 shl 16), 1 shl 16).use { input ->
            val header = ByteArray(512)
            val buf = ByteArray(1 shl 16)
            while (true) {
                if (!block(input, header)) throw IOException("The archive is cut short")
                if (header.all { it == 0.toByte() }) return
                val short = text(header, 0, 100)
                val prefix = text(header, 345, 155)
                val name = if (prefix.isEmpty()) short else "$prefix/$short"
                val size = octal(header, 124, 12)
                val target = inside(root, name)
                when (header[156].toInt().toChar()) {
                    '5' -> target.mkdirs()
                    '0', '\u0000' -> {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            var left = size
                            while (left > 0) {
                                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) throw IOException("The archive is cut short")
                                out.write(buf, 0, n)
                                left -= n
                            }
                        }
                        skip(input, (512 - size % 512) % 512)
                    }
                    else -> throw IOException("Not a file or a folder: $name")
                }
            }
        }
    }

    // Where a name in the archive goes: under root, or nowhere.
    fun inside(root: File, name: String): File {
        val clean = name.removePrefix("./").trimEnd('/')
        if (clean.isEmpty() || clean == ".") return root
        if (clean.startsWith("/") || '\\' in clean || clean.split('/').any { it == ".." })
            throw IOException("Outside the folder: $name")
        val f = File(root, clean).canonicalFile
        if (!f.path.startsWith(root.path + File.separator)) throw IOException("Outside the folder: $name")
        return f
    }

    private fun block(input: InputStream, into: ByteArray): Boolean {
        var got = 0
        while (got < into.size) {
            val n = input.read(into, got, into.size - got)
            if (n < 0) return false
            got += n
        }
        return true
    }

    private fun skip(input: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val s = input.skip(left)
            if (s <= 0) { if (input.read() < 0) throw IOException("The archive is cut short"); left-- } else left -= s
        }
    }

    private fun text(b: ByteArray, at: Int, len: Int): String {
        var end = at
        while (end < at + len && b[end] != 0.toByte()) end++
        return String(b, at, end - at, Charsets.UTF_8)
    }

    private fun octal(b: ByteArray, at: Int, len: Int): Long {
        val s = text(b, at, len).trim()
        if (s.isEmpty()) return 0
        return s.toLongOrNull(8)?.takeIf { it >= 0 } ?: throw IOException("A size the archive can't have")
    }
}
