package uk.noammm.kav.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uk.noammm.kav.Prefs
import uk.noammm.kav.SavedTripReminders
import uk.noammm.kav.UsualRides
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Backup {
    const val VERSION = 1

    const val MIME = "application/octet-stream"

    class NotABackup : Exception()

    data class Restored(val favourites: Int, val trips: Int, val recents: Int)

    fun suggestedName(nowMs: Long = System.currentTimeMillis()): String =
        "kav-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs)) + ".kav"

    fun looksLikeBackup(ctx: Context, uri: Uri): Boolean {
        if ((uri.lastPathSegment ?: uri.path ?: "").endsWith(".$EXT", true)) return true
        val name = runCatching {
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        return name?.endsWith(".$EXT", true) == true
    }

    private const val EXT = "kav"

    // Off the main thread: a cloud provider can take seconds to fetch or upload the file.
    suspend fun write(ctx: Context, uri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val doc = Prefs.backupJson(ctx)
                .put("kav", VERSION)
                .put("saved", System.currentTimeMillis())
                .put("app", Updates.installedVersion(ctx))
                .put("placeRoutes", RecentRoutes.backup(ctx))
                .put("usualRides", UsualRides.backup(ctx))
                .put("savedTrips", SavedTrips.backup(SavedTrips.dir(ctx)))
                .put("savedTripReminders", SavedTripReminders.backup(ctx, SavedTrips.list(SavedTrips.dir(ctx)).map { it.id }))
            val out = ctx.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("no stream")
            out.use { it.write(doc.toString(2).toByteArray(Charsets.UTF_8)) }
        }
    }

    private fun open(ctx: Context, uri: Uri): JSONObject {
        val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw java.io.IOException("no stream")
        val o = try { JSONObject(text) } catch (e: Exception) { throw NotABackup() }
        if (o.optInt("kav", -1) !in 1..VERSION) throw NotABackup()
        return o
    }

    // The server other than Kav's own that importing the file would have Kav use (Prefs.restoreBackup), by its host's name,
    // for the rider to know before they do; empty for none and for a file that can't be read, which its import says.
    suspend fun otherServer(ctx: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        runCatching { otherServer(open(ctx, uri)) }.getOrDefault("")
    }

    internal fun otherServer(o: JSONObject): String =
        KavLive.serverAddress(o.optString("kavServer"))?.takeIf { it != KavLive.KAV_SERVER }?.let { java.net.URI(it).host }.orEmpty()

    suspend fun read(ctx: Context, uri: Uri): Result<Restored> = withContext(Dispatchers.IO) {
        runCatching {
            val o = open(ctx, uri)
            Prefs.restoreBackup(ctx, o)
            if (o.has("trips")) RecentRoutes.restore(ctx, o.optJSONArray("placeRoutes"))
            o.optJSONArray("usualRides")?.let { UsualRides.restore(ctx, it) }
            // Only what the file holds is restored: a backup from before trips were kept leaves the phone's as they are.
            o.optJSONArray("savedTrips")?.let {
                val now = System.currentTimeMillis()
                SavedTrips.restore(SavedTrips.dir(ctx), it, now)
                SavedTripReminders.restore(ctx, o.optJSONArray("savedTripReminders"), now)
            }
            restored(o)
        }
    }

    // What the file brought, for the rider to see it's theirs: the trips they kept among the trips.
    internal fun restored(o: JSONObject): Restored {
        fun count(key: String) = o.optJSONArray(key)?.length() ?: 0
        return Restored(count("favourites"), count("savedTrips") + count("trips"), count("recents"))
    }
}
