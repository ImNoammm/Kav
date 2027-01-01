package uk.noammm.kav.ui

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uk.noammm.kav.data.MapFile
import uk.noammm.kav.data.MapPack
import uk.noammm.kav.data.MapTileProvider

// Maps are drawn by Kav's own engine (RustDrawer, android/map), and by MapLibre (LibreMap) on a phone that can't have it: at
// once where its graphics refuse the engine or draw wrong, and from the next start where Kav crashed as the engine started, or
// natively twice after that. It stays with MapLibre until Kav is installed again, by an update as well.
//
// To compare the two: `adb shell setprop log.tag.KavOldMap DEBUG` before Kav starts gives MapLibre, and `adb logcat -s
// KavMapEngine` says which one draws.
internal object MapEngine {
    private const val LOG = "KavMapEngine"
    // As decided when Kav started, and whether this phone's graphics have refused it since.
    private var on: Boolean? = null
    private var out by mutableStateOf(false)
    private var drew = false

    // Whether the engine draws this kind of map: not OpenFreeMap's until its files are on the phone, as its servers have no one file.
    fun draws(ctx: Context, type: MapFile.Type): Boolean {
        if (!MAP_ON_SURFACE || out || !(on ?: start(ctx.applicationContext))) return false
        val from = MapFile.provider(type)
        return from !is MapTileProvider.OpenFreeMap || from.pack.state is MapPack.State.Ready
    }

    private fun notes(ctx: Context) = ctx.getSharedPreferences("map-engine", Context.MODE_PRIVATE)
    private fun build(ctx: Context) = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime

    private fun start(ctx: Context): Boolean {
        val can = !Log.isLoggable("KavOldMap", Log.DEBUG) && allowed(ctx) && loaded()
        on = can
        if (can) Log.i(LOG, "maps are drawn by Kav's own engine")
        return can
    }

    private fun loaded() = try { System.loadLibrary("kavmap"); true } catch (e: UnsatisfiedLinkError) { Log.w(LOG, "no engine in this build: ${e.message}"); false }

    private fun allowed(ctx: Context): Boolean {
        val notes = notes(ctx)
        if (notes.getLong("refused", 0) == build(ctx)) { Log.i(LOG, "MapLibre: the engine was refused on this phone"); return false }
        val pid = notes.getInt("pid", 0)
        val undrawn = notes.getInt("undrawn", 0)
        if (pid == 0 || !blamed(undrawn, ending(ctx, pid))) return true
        // One crash counts once, and in another build from nothing again.
        val crashes = if (notes.getLong("crashed", 0) == build(ctx)) notes.getInt("crashes", 0) + 1 else 1
        notes.edit().remove("pid").remove("undrawn").putLong("crashed", build(ctx)).putInt("crashes", crashes).apply()
        // Once it has drawn, a crash may be anything else's: the second one is held against it.
        if (undrawn == 0 && crashes < 2) return true
        note(ctx, "Kav crashed with it")
        return false
    }

    // How the process that had it ended (ApplicationExitInfo.REASON_...), null where Android can't say.
    private fun ending(ctx: Context, pid: Int): Int? = if (Build.VERSION.SDK_INT < 30) null else
        ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, pid, 1).firstOrNull()?.reason

    // Whether the engine is what ended it: it crashed natively, or in any way before the engine got to draw. Where Android doesn't
    // say how it ended, once it never got to draw twice in a row: a Kav closed or updated within a second of its start ends so too.
    // undrawn: the runs in a row that started it and never drew.
    internal fun blamed(undrawn: Int, reason: Int?): Boolean = when (reason) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> true
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> undrawn > 0
        null, ApplicationExitInfo.REASON_UNKNOWN, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_OTHER -> undrawn > 1
        else -> false
    }

    // Just before the engine first draws in this run, on its own thread: written before anything of it touches the graphics. A map made and
    // never shown doesn't count.
    fun starting(ctx: Context) {
        val notes = notes(ctx)
        if (notes.getInt("pid", 0) != android.os.Process.myPid())
            notes.edit().putInt("pid", android.os.Process.myPid()).putInt("undrawn", notes.getInt("undrawn", 0) + 1).commit()
    }

    // It has drawn a frame.
    fun drew(ctx: Context) {
        if (drew) return
        drew = true
        notes(ctx).edit().putInt("undrawn", 0).apply()
    }

    // It can't draw on this phone: every map goes over to MapLibre.
    fun refused(ctx: Context, why: String) {
        note(ctx, why)
        out = true
    }

    // It couldn't read a style or its map file: MapLibre for the rest of this run.
    fun failed(why: String) {
        Log.w(LOG, "MapLibre for now: $why")
        out = true
    }

    private fun note(ctx: Context, why: String) {
        Log.w(LOG, "MapLibre from now on: $why")
        notes(ctx).edit().putLong("refused", build(ctx)).apply()
    }
}
