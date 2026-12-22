package uk.noammm.kav.ext

import java.io.File

// Languages: a package of its own kind, as a theme is ("kind": "theme", Themes), with Kav's words in another language.
// Data, read without running any code:
//
//   "kind": "language",
//   "language": {"name": "<its name, in itself>", "code": "<BCP 47>", "direction": "ltr", "words": "words.json"}
//
// code: the language, for its dates and the voice that reads alerts. direction: "ltr" or "rtl", which Kav's screens then
// follow. The words file is one JSON object, Kav's English text to its own: {"Settings": "...", "{1} stops": "..."}. {1}
// to {9} stand for what Kav fills in, a number or a name, and are put into its text as Kav filled them.
//
// Kav calls each a language everywhere, lists them apart from extensions and themes, and applies one at a time, from
// Settings, Language and time or from Extensions (ui/ExtLanguage.kt). Applied means switched on. What it has no words
// for, a text it leaves out or one a newer Kav added, is in Kav's own English or Hebrew, the rider's choice (T.lang), as
// everything that only knows those two is: other extensions' texts, alerts. Off, gone, blocked or in safe mode, all of
// Kav is.
object Languages {
    const val KIND = "language"
    private const val NAME_MAX = 24
    internal const val FILE_MAX = 2 shl 20
    private val CODE = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}")
    private val PATH = Regex("([A-Za-z0-9_-][A-Za-z0-9._-]{0,95}/){0,3}[A-Za-z0-9_-][A-Za-z0-9._-]{0,90}\\.json")
    private val SLOT = Regex("\\{([1-9])\\}")

    // The language a package brings, null for any other kind. Throws TrustError for one Kav can't use.
    fun of(m: Manifest, identity: String = "", sha256: String = ""): Screens.Language? {
        if (!m.isLanguage) return null
        val o = m.json.optJSONObject("language") ?: throw TrustError("language: nothing says which")
        val name = Names.clean(o.optString("name"))
        if (name.isEmpty() || name.length > NAME_MAX) throw TrustError("language: its name isn't 1 to $NAME_MAX characters")
        val code = o.optString("code").takeIf { CODE.matches(it) } ?: throw TrustError("language: its code isn't a language's")
        val direction = o.optString("direction").takeIf { it == "ltr" || it == "rtl" } ?: throw TrustError("language: its direction isn't ltr or rtl")
        val words = o.optString("words").takeIf { PATH.matches(it) } ?: throw TrustError("language: its words aren't a .json file")
        return Screens.Language(identity, sha256, name, code, direction == "rtl", words)
    }

    // At install: its words are in the package, and Kav can read them.
    fun check(m: Manifest, files: Map<String, ByteArray>) {
        val l = of(m) ?: return
        read(files[l.words] ?: throw TrustError("language: its words aren't in the package"), l)
    }

    // The languages to switch off when identity is applied, so only it is on; with null, all of them.
    fun toSwitchOff(installed: List<Registry.Installed>, identity: String?): List<String> =
        installed.filter { it.manifest.isLanguage && it.enabled && it.identity != identity }.map { it.identity }

    // An installed one's words, from its package in the extensions folder; null when they aren't there. Reads a file.
    fun load(dir: File, l: Screens.Language): Words? = runCatching {
        val root = Registry.packageDir(dir, l.sha256)
        val f = File(root, l.words)
        if (!f.canonicalPath.startsWith(root.canonicalPath + File.separator) || f.length() > FILE_MAX) return null
        read(f.readBytes(), l)
    }.getOrNull()

    fun read(bytes: ByteArray, l: Screens.Language): Words {
        val o = StrictJson.obj(bytes, FILE_MAX)
        val whole = HashMap<String, String>()
        val filled = ArrayList<Filled>()
        for (k in o.keys()) {
            val v = o.opt(k) as? String ?: throw TrustError("language: not a text: ${k.take(60)}")
            // A text left empty isn't translated yet: Kav's own stays.
            if (v.isEmpty()) continue
            if (SLOT.containsMatchIn(k)) filled += Filled.of(k, v) ?: throw TrustError("language: bad {1} to {9}: ${k.take(60)}")
            else whole[k] = v
        }
        // Of two that fit a text, the one with more of its own words is the closer: "{1} stops left" before "{1} stops".
        return Words(l, whole, filled.sortedByDescending { it.own })
    }

    // Kav's words in an added language. Immutable but for what it remembers; asked on any thread, for every text Kav draws.
    class Words internal constructor(
        val of: Screens.Language, private val whole: Map<String, String>, private val filled: List<Filled>,
    ) {
        // Android's names of its days and months, for any it doesn't bring (symbols); with the digits the rest of Kav has.
        val locale: java.util.Locale = java.util.Locale.forLanguageTag(of.code + "-u-nu-latn")

        // The names of days and months it brings, as texts of its own: "Tuesday" and "December", "Tue" and "Dec" where
        // there's little room. A long one stands for its short one. null when it brings none: Android's are all there is.
        private val symbols: java.text.DateFormatSymbols? by lazy {
            val en = java.text.DateFormatSymbols(java.util.Locale.ENGLISH)
            val all = en.weekdays + en.shortWeekdays + en.months + en.shortMonths
            if (all.none { it.isNotEmpty() && it in whole }) null
            else java.text.DateFormatSymbols(locale).also { s ->
                fun named(long: Array<String>, short: Array<String>?, now: Array<String>) = Array(now.size) { i ->
                    short?.getOrNull(i)?.let(whole::get) ?: long.getOrNull(i)?.let(whole::get) ?: now[i]
                }
                s.weekdays = named(en.weekdays, null, s.weekdays)
                s.shortWeekdays = named(en.weekdays, en.shortWeekdays, s.shortWeekdays)
                s.months = named(en.months, null, s.months)
                s.shortMonths = named(en.months, en.shortMonths, s.shortMonths)
            }
        }

        // f, with the names it brings.
        fun <F : java.text.DateFormat> named(f: F): F {
            symbols?.let { (f as? java.text.SimpleDateFormat)?.dateFormatSymbols = it }
            return f
        }

        // Written in Hebrew letters: its own voice reads them, not the Hebrew one.
        val hebrewLetters: Boolean = whole.values.count { t -> t.any { it in '\u05D0'..'\u05EA' } } * 2 > whole.size

        // The texts with something filled in, as last said ("" for one it has no words for): most are drawn many times.
        private val said = java.util.concurrent.ConcurrentHashMap<String, String>()

        // Its words for a text of Kav's, given in English, or null when it has none.
        fun say(text: String): String? {
            whole[text]?.let { return it }
            if (filled.isEmpty() || text.isEmpty()) return null
            said[text]?.let { return it.ifEmpty { null } }
            val s = filled.firstNotNullOfOrNull { it.say(text) }
            if (said.size >= REMEMBERED) said.clear()
            said[text] = s.orEmpty()
            return s
        }
    }

    private const val REMEMBERED = 2000

    // A text with something filled in: parts are its own words, before, between and after what's filled in, slots which
    // of {1} to {9} is filled in after each.
    internal class Filled private constructor(private val parts: List<String>, private val slots: List<Char>, private val to: String) {
        val own = parts.sumOf { it.length }

        fun say(text: String): String? {
            if (text.length < own + slots.size || !text.startsWith(parts.first()) || !text.endsWith(parts.last())) return null
            val end = text.length - parts.last().length
            var at = parts.first().length
            val values = HashMap<Char, String>()
            for (i in slots.indices) {
                // What's filled in is never empty, and goes on to the first place the words after it come.
                val next = if (i == slots.lastIndex) end else text.indexOf(parts[i + 1], at + 1)
                if (next <= at || next > end) return null
                values[slots[i]] = text.substring(at, next)
                at = if (i == slots.lastIndex) next else next + parts[i + 1].length
            }
            // Put in all at once, so a {2} inside a name that was filled in is never taken for a place of its own.
            return SLOT.replace(to) { values.getValue(it.groupValues[1][0]) }
        }

        companion object {
            // Null when Kav couldn't tell what was filled in: the same number twice, two with nothing between them,
            // no words of its own, or a number in the answer that isn't in Kav's text.
            fun of(from: String, to: String): Filled? {
                val found = SLOT.findAll(from).toList()
                val slots = found.map { it.groupValues[1][0] }
                val parts = ArrayList<String>()
                var at = 0
                for (f in found) { parts += from.substring(at, f.range.first); at = f.range.last + 1 }
                parts += from.substring(at)
                if (slots.toSet().size != slots.size || parts.drop(1).dropLast(1).any { it.isEmpty() } || parts.none { p -> p.any { it.isLetter() } }) return null
                if (SLOT.findAll(to).any { it.groupValues[1][0] !in slots }) return null
                return Filled(parts, slots, to)
            }
        }
    }
}

// A manifest's words, as it gives them: {"en": "Rides", "he": "...", "fr": "..."}. more: any added language's
// (Languages), by its code in small letters.
data class Texts(val en: String, val he: String, val more: Map<String, String> = emptyMap()) {
    // The ones for the rider: in the added language when it has them, else in Kav's own English or Hebrew.
    val said: String get() = inAdded(more) ?: if (uk.noammm.kav.ui.T.hebrew) he.ifEmpty { en } else en.ifEmpty { he }

    companion object {
        val NONE = Texts("", "")
        private const val LONGEST = 2000

        // Of texts by language code, the added language's, or null: "pt-BR" takes "pt" when there is no "pt-br".
        fun inAdded(more: Map<String, String>): String? =
            if (more.isEmpty()) null else uk.noammm.kav.ui.T.words?.of?.code?.lowercase()?.let { more[it] ?: more[it.substringBefore('-')] }

        fun of(o: org.json.JSONObject, max: Int = LONGEST) = Texts((o.opt("en") as? String).orEmpty(), (o.opt("he") as? String).orEmpty(), more(o, max))

        // A text that isn't one, is empty or is too long is left out: Kav's own two are there for it.
        fun more(o: org.json.JSONObject?, max: Int = LONGEST): Map<String, String> = o?.keys()?.asSequence().orEmpty()
            .filter { it != "en" && it != "he" }.mapNotNull { k -> (o!!.opt(k) as? String)?.takeIf { it.isNotEmpty() && it.length <= max }?.let { k.lowercase() to it } }.toMap()
    }
}
