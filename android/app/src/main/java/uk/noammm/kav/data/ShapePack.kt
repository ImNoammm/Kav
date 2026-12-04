package uk.noammm.kav.data

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

// Route shapes kept on the phone, so a line's road is drawn with no request. Optional, and only when the rider taps to
// download it: Kav's published open data (https://kavapp.link/data), its roads file, checked against the sha256 in the
// manifest and turned into a compact index of route id -> encoded road. A route the pack doesn't have is asked for as before.
object ShapePack {
    private const val BASE = "https://kavapp.link/data/v1/"
    private const val FILE = "roads.geojson.gz"

    enum class Phase { None, Downloading, Verifying, Indexing, Failed }

    var phase by mutableStateOf(Phase.None); private set
    var progress by mutableStateOf(0f); private set
    var routes by mutableStateOf(0); private set
    var bytes by mutableStateOf(0L); private set
    var built by mutableStateOf(""); private set

    private var dir: File? = null
    private var index: HashMap<Int, Long>? = null // route id -> offset shl 24 or length

    fun load(ctx: Context) {
        dir = File(ctx.applicationContext.filesDir, "shape-pack")
        refresh()
    }

    val busy get() = phase == Phase.Downloading || phase == Phase.Verifying || phase == Phase.Indexing
    val ready get() = routes > 0 && !busy

    private fun refresh() {
        val d = dir ?: return
        index = null
        val idx = File(d, "pack.idx"); val dat = File(d, "pack.dat")
        if (!idx.isFile || !dat.isFile) { routes = 0; bytes = 0; built = ""; return }
        try {
            DataInputStream(BufferedInputStream(idx.inputStream())).use { it.readInt(); routes = it.readInt(); built = it.readUTF() }
            bytes = dat.length() + idx.length()
        } catch (e: Exception) { routes = 0; bytes = 0; built = "" }
    }

    private fun index(): HashMap<Int, Long>? {
        index?.let { return it }
        val d = dir ?: return null
        return try {
            val map = HashMap<Int, Long>()
            DataInputStream(BufferedInputStream(File(d, "pack.idx").inputStream())).use { s ->
                s.readInt(); val n = s.readInt(); s.readUTF()
                repeat(n) { map[s.readInt()] = s.readLong() }
            }
            map.also { index = it }
        } catch (e: Exception) { null }
    }

    // The route's road as the server's answer to shape/<route> has it, or null when the pack has none for it.
    fun answer(route: Int): String? {
        if (routes == 0 || busy) return null
        val d = dir ?: return null
        val packed = index()?.get(route) ?: return null
        return try {
            val off = packed ushr 24; val len = (packed and 0xFFFFFF).toInt()
            RandomAccessFile(File(d, "pack.dat"), "r").use { f ->
                val b = ByteArray(len); f.seek(off); f.readFully(b)
                JSONObject().put("shape", String(b, Charsets.US_ASCII)).toString()
            }
        } catch (e: Exception) { null }
    }

    fun delete() {
        if (busy) return
        dir?.deleteRecursively()
        phase = Phase.None; refresh()
    }

    fun start() {
        val d = dir ?: return
        if (busy) return
        phase = Phase.Downloading; progress = 0f
        Thread {
            val tmp = File(d, "roads.part")
            try {
                d.mkdirs()
                val manifest = JSONObject(fetchText(BASE + "manifest.json"))
                val files = manifest.getJSONArray("files")
                var want = ""; var size = 0L
                for (i in 0 until files.length()) files.getJSONObject(i).let { if (it.getString("name") == FILE) { want = it.getString("sha256"); size = it.getLong("size") } }
                if (want.isEmpty()) throw IllegalStateException("not in manifest")
                val sha = MessageDigest.getInstance("SHA-256")
                val c = URL(BASE + FILE).openConnection() as HttpURLConnection
                c.connectTimeout = 20_000; c.readTimeout = 30_000
                c.inputStream.use { ins -> tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        out.write(buf, 0, n); sha.update(buf, 0, n); done += n
                        progress = if (size > 0) (done.toFloat() / size).coerceAtMost(1f) else 0f
                    }
                } }
                phase = Phase.Verifying
                val got = sha.digest().joinToString("") { "%02x".format(it) }
                if (!got.equals(want, true)) throw IllegalStateException("checksum differs")
                phase = Phase.Indexing
                val n = convert(tmp, d, manifest.optString("built"))
                tmp.delete()
                if (n == 0) throw IllegalStateException("no roads")
                phase = Phase.None; refresh()
            } catch (e: Exception) {
                tmp.delete(); File(d, "pack.new").delete(); File(d, "pack.idx.new").delete()
                phase = Phase.Failed; refresh()
            }
        }.start()
    }

    private fun fetchText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    // Reads the file one road at a time; a road is written once, and every route it serves points at it.
    private fun convert(gz: File, d: File, built: String): Int {
        val dat = File(d, "pack.new"); val idx = File(d, "pack.idx.new")
        val map = LinkedHashMap<Int, Long>()
        var off = 0L
        BufferedOutputStream(dat.outputStream()).use { out ->
            JsonReader(InputStreamReader(GZIPInputStream(BufferedInputStream(gz.inputStream()), 64 * 1024), Charsets.UTF_8)).use { r ->
                r.beginObject()
                while (r.hasNext()) {
                    if (r.nextName() != "features") { r.skipValue(); continue }
                    r.beginArray()
                    while (r.hasNext()) {
                        val ids = ArrayList<Int>(); var line: String? = null
                        r.beginObject()
                        while (r.hasNext()) when (r.nextName()) {
                            "properties" -> {
                                r.beginObject()
                                while (r.hasNext()) if (r.nextName() == "route_ids") {
                                    r.beginArray()
                                    while (r.hasNext()) {
                                        val s = if (r.peek() == JsonToken.NUMBER) r.nextLong().toString() else r.nextString()
                                        s.toIntOrNull()?.let { ids.add(it) }
                                    }
                                    r.endArray()
                                } else r.skipValue()
                                r.endObject()
                            }
                            "geometry" -> {
                                r.beginObject()
                                while (r.hasNext()) if (r.nextName() == "coordinates") line = readLine(r) else r.skipValue()
                                r.endObject()
                            }
                            else -> r.skipValue()
                        }
                        r.endObject()
                        val text = line
                        if (text != null && text.length > 1 && ids.isNotEmpty() && text.length < 0xFFFFFF) {
                            val b = text.toByteArray(Charsets.US_ASCII)
                            out.write(b)
                            for (id in ids) map[id] = (off shl 24) or b.size.toLong()
                            off += b.size
                        }
                    }
                    r.endArray()
                }
                r.endObject()
            }
        }
        DataOutputStream(BufferedOutputStream(idx.outputStream())).use { o ->
            o.writeInt(1); o.writeInt(map.size); o.writeUTF(built)
            for ((k, v) in map) { o.writeInt(k); o.writeLong(v) }
        }
        File(d, "pack.dat").delete(); File(d, "pack.idx").delete()
        if (!dat.renameTo(File(d, "pack.dat")) || !idx.renameTo(File(d, "pack.idx"))) return 0
        return map.size
    }

    // [[lon, lat], ...] as an encoded polyline of (lat, lon), 5 decimals, as the server's answers are.
    private fun readLine(r: JsonReader): String {
        val sb = StringBuilder(); var pLat = 0L; var pLon = 0L
        r.beginArray()
        while (r.hasNext()) {
            r.beginArray()
            val lon = Math.round(r.nextDouble() * 1e5); val lat = Math.round(r.nextDouble() * 1e5)
            while (r.hasNext()) r.skipValue()
            r.endArray()
            put(sb, lat - pLat); put(sb, lon - pLon); pLat = lat; pLon = lon
        }
        r.endArray()
        return sb.toString()
    }

    private fun put(sb: StringBuilder, v: Long) {
        var x = if (v < 0) (v shl 1).inv() else v shl 1
        while (x >= 0x20) { sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar()); x = x shr 5 }
        sb.append((x.toInt() + 63).toChar())
    }
}
