package uk.noammm.kav.data

import okhttp3.Cache
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.android.MapLibre
import org.maplibre.android.RenderingEngine
import org.maplibre.android.WellKnownTileServer
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.File
import java.io.IOException

// GovMap's tile server answers only its own site: a request has to come from www.govmap.gov.il and call itself a browser,
// anything else gets 401 or 403. Requests to that host alone say so; every other request the map makes goes out as
// MapLibre sends it.
object GovMapTiles {
    const val HOST = "basemaps.govmap.gov.il"
    const val HOST_URL = "https://$HOST"
    private const val SITE = "https://www.govmap.gov.il/"
    private const val AGENT = "Mozilla/5.0 (Linux; Android) Kav"

    private var installed = false
    private val client = lazy {
        OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 20 })
            .proxyAuthenticator(RiderProxy.okHttp)
            .addInterceptor { chain ->
                val r = chain.request()
                chain.proceed(if (r.url.host == HOST) r.newBuilder().header("Referer", SITE).header("User-Agent", AGENT).build() else r)
            }
            .build()
    }
    // The same for Kav's own engine, which keeps what it fetched here: MapLibre has a store of its own.
    private var keeping: OkHttpClient? = null

    // The map's open connections closed, when the rider's proxy changes (RiderProxy).
    fun dropConnections() { if (client.isInitialized()) client.value.connectionPool.evictAll() }

    // MapLibre, set up the first time a map is made, with this client: MapLibre's own takes as many requests a host.
    @Synchronized fun mapLibre(ctx: android.content.Context) {
        // Drawn with OpenGL ES on every phone: left to itself, MapLibre takes Vulkan wherever the phone has it.
        MapLibre.getInstance(ctx.applicationContext, null, WellKnownTileServer.MapLibre, RenderingEngine.Type.OPENGL)
        if (installed) return
        installed = true
        HttpRequestUtil.setOkHttpClient(client.value)
    }

    // Where GitHub sent the last request for a map file on to: that address holds for some minutes, and asking for it again
    // each time took as long as the piece itself.
    @Volatile private var sentOn: Pair<String, String>? = null

    // A piece of Kav's map file for Kav's own engine, while the file isn't on the phone: kept once it came (MapPieces), null when
    // these bytes of it didn't come.
    fun piece(ctx: android.content.Context, url: String, at: Long, len: Int): ByteArray? {
        val part = MapPacks.STANDARD.parts[0]
        if (url != part.url) return fetched(url, at, len)
        val kept = synchronized(this) { pieces ?: MapPieces(File(ctx.cacheDir, "map-pieces"), part.bytes).also { pieces = it } }
        return kept.read(at, len) { from, n -> fetched(url, from, n) }
    }
    private var pieces: MapPieces? = null

    private fun fetched(url: String, at: Long, len: Int): ByteArray? {
        val known = sentOn?.takeIf { it.first == url }?.second
        fun ask(address: String) = client.value.newCall(Request.Builder().url(address).header("Range", "bytes=$at-${at + len - 1}").build()).execute().use { r ->
            if (r.code != 206) null else r.body?.source()?.let { s -> s.request(len.toLong()); s.buffer.readByteArray(minOf(len.toLong(), s.buffer.size)) }
                .also { sentOn = url to r.request.url.toString() }
        }
        if (known != null) { ask(known)?.let { return it }; sentOn = null }
        return ask(url)
    }

    // A picture tile for Kav's own engine: null when there is none there.
    fun picture(ctx: android.content.Context, url: String): ByteArray? {
        val asks = synchronized(this) {
            keeping ?: client.value.newBuilder().cache(Cache(File(ctx.cacheDir, "map-pictures"), 50L shl 20)).build().also { keeping = it }
        }
        return asks.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (r.isSuccessful) r.body?.bytes()?.takeIf { it.isNotEmpty() } else if (noneThere(r.request.url.host, r.code)) null else throw IOException("${r.code}")
        }
    }

    // GovMap's server answers 403 where it has no tile, as for the photos' names over the sea (a request it refuses gets 401). Taken
    // as a failure, one such tile kept the whole map covered for as long as it was in view.
    internal fun noneThere(host: String, code: Int) = code == 404 || code == 403 && host == HOST
}
