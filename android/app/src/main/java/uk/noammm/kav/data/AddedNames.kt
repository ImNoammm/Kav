package uk.noammm.kav.data

import android.content.Context
import org.json.JSONObject
import uk.noammm.kav.Prefs
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.GZIPInputStream

// The languages names can be shown in beside Hebrew and English: stops', stations', towns' and lines' ends' (AddedNames),
// and the map's (MapLabels). label: each in itself.
enum class NameLanguage(val code: String, val label: String) {
    ARABIC("ar", "العربية"),
    RUSSIAN("ru", "Русский");

    companion object {
        fun of(code: String?): NameLanguage? = entries.firstOrNull { it.code == code }
    }
}

// Names in a language the timetable doesn't bring, each by its Hebrew one. They are a file of their own beside the
// timetable's (NameFiles), which only a phone whose rider picked that language fetches: the timetable is the same for
// everyone. In Arabic nearly every name has the ministry's; in Russian only the train stations (the railway's names) and
// most towns do. What has none is shown as StopNames.english says.
class AddedNames(val language: NameLanguage, private val names: Map<String, String>) {
    fun of(hebrew: String): String? = names[hebrew]

    // Back in Hebrew, for a name kept or passed on as it was shown. Of several with one name here, the first.
    private val hebrew: Map<String, String> by lazy { HashMap<String, String>(names.size).apply { for ((he, n) in names) putIfAbsent(n, he) } }
    fun hebrewOf(name: String): String? = hebrew[name]

    // Every stop's name and town as search reads them (folded): as they're written, and as words. Kept for the timetable
    // they were made of.
    class Sought(val net: Net, val hay: Array<String>, val words: Array<String>)
    @Volatile private var sought: Sought? = null

    fun sought(net: Net): Sought = sought?.takeIf { it.net === net } ?: synchronized(this) {
        sought?.takeIf { it.net === net } ?: Sought(
            net,
            Array(net.nStops) { nameAndTown((of(net.name[it]) ?: of(net.name[it].substringBefore('/').trim())).orEmpty(), of(net.city.getOrElse(net.townFor[it]) { "" }).orEmpty()) },
            Array(net.nStops) { of(net.name[it])?.let(::spacedWords).orEmpty() },
        ).also { sought = it }
    }

    companion object {
        // One name a line, the Hebrew and the other with a tab between them, gzipped (tools/export_web_bundle.py).
        fun read(language: NameLanguage, file: ByteArray): AddedNames {
            val names = HashMap<String, String>()
            GZIPInputStream(ByteArrayInputStream(file)).reader().useLines { lines ->
                for (l in lines) {
                    val tab = l.indexOf('\t')
                    if (tab > 0 && tab < l.length - 1) names[l.substring(0, tab)] = l.substring(tab + 1)
                }
            }
            return AddedNames(language, names)
        }

        // The ministry writes many Arabic names with their vowels, and Hebrew's v, p and g with letters most keyboards
        // don't have. Letters riders type for one another count as the same, in what's typed and in the names.
        fun folded(s: String): String {
            if (s.none { it in '\u0600'..'\u06FF' }) return s
            val out = StringBuilder(s.length)
            for (c in s) when (c) {
                in '\u064B'..'\u065F', '\u0670', '\u0640', '\u0621' -> {}
                '\u0622', '\u0623', '\u0625', '\u0671' -> out.append('\u0627')
                '\u0624' -> out.append('\u0648')
                '\u0626', '\u0649', '\u06CC' -> out.append('\u064A')
                '\u0629' -> out.append('\u0647')
                '\u06A4' -> out.append('\u0641')
                '\u067E' -> out.append('\u0628')
                '\u0686', '\u063A', '\u06AF' -> out.append('\u062C')
                '\u06A9' -> out.append('\u0643')
                else -> out.append(c)
            }
            return out.toString()
        }
    }
}

// The names' files on the phone, one for each language, from where the timetable comes from (Timetable): names.json says
// which there are, with each one's hash and size, and is signed with the timetable's key. Fetched when a language is
// picked, then looked at again once a week, as names hardly change.
internal object NameFiles {
    private const val MANIFEST = "names.json"
    private const val FORMAT = "KAVNAMES1"
    private const val WEEK_MS = 7 * 24 * 60 * 60 * 1000L

    class Entry(val sha256: String, val size: Long)

    // The file's hash and size as the manifest gives them; null when it has none for that language or isn't one.
    fun entry(manifest: ByteArray, language: NameLanguage): Entry? = runCatching {
        val o = JSONObject(manifest.toString(Charsets.UTF_8)).takeIf { it.getString("format") == FORMAT } ?: return null
        o.getJSONObject("names").optJSONObject(language.code)?.let { Entry(it.getString("sha256"), it.getLong("size")) }
    }.getOrNull()

    private fun file(ctx: Context, language: NameLanguage) = File(Timetable.store(ctx).names, "${language.code}.gz")

    // The names the rider picked, from the phone; the ones there are until then, with none there. Reads a file.
    fun open(ctx: Context) {
        val want = Prefs.stopNamesAdded(ctx)
        if (want == StopNames.added?.language) return
        val f = want?.let { file(ctx, it) }?.takeIf { it.exists() }
        StopNames.added = f?.let { runCatching { AddedNames.read(want, it.readBytes()) }.getOrElse { _ -> f.delete(); null } }
    }

    // Fetched if they aren't on the phone, on any network, as the rider asked for them; a newer copy once a week, as the
    // timetable's own network rule has it. Blocks, so off the main thread.
    @Synchronized fun refresh(ctx: Context) {
        val want = Prefs.stopNamesAdded(ctx) ?: return
        val f = file(ctx, want)
        if (f.exists() && (System.currentTimeMillis() - f.lastModified() in 0 until WEEK_MS || !Prefs.timetableUpdates(ctx) ||
                Timetable.metered(ctx) && !Prefs.timetableOnMobile(ctx))) return
        val manifest = Timetable.signed(ctx, MANIFEST) ?: return
        val e = entry(manifest, want) ?: return
        if (f.exists() && TimetableStore.sha256(f.readBytes()) == e.sha256) { f.setLastModified(System.currentTimeMillis()); return }
        val body = Timetable.file(ctx, "names-${want.code}.gz") ?: return
        if (body.size.toLong() != e.size || TimetableStore.sha256(body) != e.sha256) return
        val names = runCatching { AddedNames.read(want, body) }.getOrNull() ?: return
        f.parentFile?.mkdirs()
        val part = File(f.path + ".part")
        part.writeBytes(body)
        if (part.renameTo(f) && Prefs.stopNamesAdded(ctx) == want) StopNames.added = names
    }

    // The picked language's names shown, or fetched and then shown, from any thread.
    fun want(ctx: Context) {
        val app = ctx.applicationContext
        if (Prefs.stopNamesAdded(app) == StopNames.added?.language) return
        Thread {
            open(app)
            if (StopNames.added == null) runCatching { refresh(app) }
        }.start()
    }
}
