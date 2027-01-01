package uk.noammm.kav.ext

import java.io.File
import uk.noammm.kav.ui.Lang

// Languages: a package of its own kind, as a theme is ("kind": "theme", Themes), with Kav's words in another language.
// Data, read without running any code:
//
//   "kind": "language",
//   "language": {"name": "<its name, in itself>", "code": "<BCP 47>", "direction": "ltr", "words": "words.json"}
//
// code: the language, for its dates and the voice that reads alerts. direction: "ltr" or "rtl", which Kav's screens then
// follow. The words file is one JSON object, Kav's English text to its own: {"Settings": "...", "{1} stops": "..."}. {1}
// to {9} stand for what Kav fills in, a number or a name, and are put into its text as Kav filled them. For a text that a
// language says in more than one way, an object:
//
//   "{1} stops": {"by": 1, "one": "...", "few": "...", "many": "...", "other": "..."}
//       by the number in {1}, as the language counts (Android's plural rules: zero, one, two, few, many, other). other is
//       required, and stands for any form left out. Without a number there, the text isn't this one.
//   "Home": {"he": {"בית": "...", "דף הבית": "..."}}
//       by the Hebrew Kav has for it there, where one English text means two things; {1} to {9} in it as in the English.
//       Each can be counted too.
//
// Kav's own added languages, Arabic and Russian, are such files in the app (BUILT_IN, assets/lang), chosen in the same
// place and read by the same code; no package, no extensions folder, and safe mode leaves them on.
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
    private val FORMS = setOf("zero", "one", "two", "few", "many", "other")

    // The languages in the app itself, in the order they're offered. Their id says which build's words are in memory.
    val BUILT_IN = listOf(
        Screens.Language("kav:ar", "kav:ar", "العربية", "ar", true, "lang/ar.json"),
        Screens.Language("kav:ru", "kav:ru", "Русский", "ru", false, "lang/ru.json"),
    )

    fun builtIn(code: String?): Screens.Language? = BUILT_IN.firstOrNull { it.code == code }
    fun isBuiltIn(l: Screens.Language) = l in BUILT_IN

    // What a new Kav opens in: the first of the phone's languages it has, English with none of them. For an added one, also
    // which of Kav's own two is under it: the one the phone has, else Hebrew.
    fun start(phone: List<String>): Pair<Lang, String?> {
        fun own(code: String) = when (code) { "he", "iw" -> Lang.HE; "en" -> Lang.EN; else -> null }
        val first = phone.firstOrNull { own(it) != null || builtIn(it) != null } ?: return Lang.EN to null
        return own(first)?.let { it to null } ?: ((phone.firstNotNullOfOrNull(::own) ?: Lang.HE) to first)
    }

    // The app's files, from its start (KavApp).
    @Volatile var assets: android.content.res.AssetManager? = null

    // One of BUILT_IN's words. Reads a file, at every start in that language: the app's own (tools/texts.py checks it), so
    // without the checks a package's file gets.
    fun load(l: Screens.Language): Words? = runCatching {
        read(org.json.JSONObject(assets!!.open(l.words).use { String(it.readBytes()) }), l, plurals(l.code))
    }.getOrNull()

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

    // count: which form a number takes, Android's own rules for the language.
    fun read(bytes: ByteArray, l: Screens.Language, count: (Double) -> String = plurals(l.code)): Words = read(StrictJson.obj(bytes, FILE_MAX), l, count)

    private fun slotsIn(text: String): Set<Char> = if ('{' !in text) emptySet() else SLOT.findAll(text).map { it.groupValues[1][0] }.toSet()

    internal fun read(o: org.json.JSONObject, l: Screens.Language, count: (Double) -> String): Words {
        val whole = HashMap<String, Entry>()
        val filled = ArrayList<Pair<Pattern, Entry>>()
        for (k in o.keys()) {
            val v = o.get(k)
            // A text left empty isn't translated yet: Kav's own stays.
            if (v is String && v.isEmpty()) continue
            fun bad(why: String): Nothing = throw TrustError("language: $why: ${k.take(60)}")
            val slots = slotsIn(k)
            val pattern = if (slots.isEmpty()) null else Pattern.of(k) ?: bad("bad {1} to {9}")
            fun text(t: Any?): String {
                if (t !is String) bad("not a text")
                if (slotsIn(t).any { it !in slots }) bad("bad {1} to {9}")
                return t
            }
            fun say(t: Any?): Say {
                if (t !is org.json.JSONObject) return Say(text(t))
                val by = ('0' + t.optInt("by")).takeIf { it in slots } ?: bad("it doesn't say which number it goes by")
                val forms = (t.keys().asSequence().toSet() - "by").onEach { if (it !in FORMS) bad("no such form, $it") }.associateWith { text(t.get(it)) }
                return Say(forms["other"]?.ifEmpty { null } ?: bad("no form for other"), by, forms.filterValues { it.isNotEmpty() })
            }
            val meanings = (v as? org.json.JSONObject)?.takeIf { it.has("he") }
            val entry = if (meanings == null) Entry(say(v), emptyList()) else {
                val he = meanings.optJSONObject("he")?.takeIf { it.length() > 0 && meanings.length() == 1 } ?: bad("its meanings aren't by the Hebrew")
                Entry(null, he.keys().asSequence().filter { he.get(it) != "" }.map { h ->
                    Meaning(h, if (SLOT.containsMatchIn(h)) Pattern.of(h) ?: bad("bad {1} to {9} in the Hebrew") else null, say(he.get(h)))
                }.toList())
            }
            if (pattern == null) whole[k] = entry else filled += pattern to entry
        }
        return Words(l, whole, filled, count)
    }

    private fun plurals(code: String): (Double) -> String {
        val rules by lazy { android.icu.text.PluralRules.forLocale(java.util.Locale.forLanguageTag(code)) }
        return { rules.select(it) }
    }

    // What a language says for a text: text, or, counted by what's in one of its slots, one of forms.
    internal class Say(val text: String, private val by: Char? = null, private val forms: Map<String, String> = emptyMap()) {
        // Whether these can go into it: a counted text needs a number, so "About Kav extensions" isn't "{1} extensions".
        fun counts(values: Map<Char, String>) = by == null || number(values.getValue(by)) != null

        fun of(values: Map<Char, String>, count: (Double) -> String): String {
            val t = if (by == null) text else number(values.getValue(by))?.let { forms[count(it)] } ?: text
            // Put in all at once, so a {2} inside a name that was filled in is never taken for a place of its own.
            return if (values.isEmpty()) t else SLOT.replace(t) { values.getValue(it.groupValues[1][0]) }
        }
    }

    // The number a filled in value is counted by: "1,240" as it is, "3-5" by its last. null when there's none in it.
    internal fun number(value: String): Double? =
        NUMBER.findAll(value.replace(",", "")).lastOrNull()?.value?.toDoubleOrNull()
    private val NUMBER = Regex("[0-9]+(\\.[0-9]+)?")

    // One meaning of an English text Kav has two for: the Hebrew that goes with it, as a pattern when something is filled in.
    internal class Meaning(private val hebrew: String, private val pattern: Pattern?, val say: Say) {
        fun fits(he: String) = if (pattern == null) hebrew == he else pattern.values(he) != null
    }

    internal class Entry(private val say: Say?, val meanings: List<Meaning>) {
        fun of(he: String): Say? = say ?: meanings.firstOrNull { it.fits(he) }?.say
        val texts get() = if (say != null) listOf(say) else meanings.map { it.say }
    }

    // Kav's words in an added language. Immutable but for what it remembers; asked on any thread, for every text Kav draws.
    class Words internal constructor(
        val of: Screens.Language, private val whole: Map<String, Entry>, filled: List<Pair<Pattern, Entry>>, private val count: (Double) -> String,
    ) {
        // The texts with something filled in, found by their first letter, or, for one that begins with what's filled in, by
        // its last. Of two that fit a text, the one with more of its own words is the closer: "{1} stops left" before
        // "{1} stops".
        private val first = filled.filter { it.first.first != null }.groupBy { it.first.first!! }.mapValues { (_, l) -> l.sortedByDescending { it.first.own } }
        private val last = filled.filter { it.first.first == null }.groupBy { it.first.last }.mapValues { (_, l) -> l.sortedByDescending { it.first.own } }

        private fun day(name: String): String? = whole[name]?.of("")?.text

        // Android's names of its days and months, for any it doesn't bring (symbols); with the digits the rest of Kav has.
        val locale: java.util.Locale = java.util.Locale.forLanguageTag(of.code + "-u-nu-latn")

        // The names of days and months it brings, as texts of its own: "Tuesday" and "December", "Tue" and "Dec" where
        // there's little room. A long one stands for its short one. null when it brings none: Android's are all there is.
        private val symbols: java.text.DateFormatSymbols? by lazy {
            val en = java.text.DateFormatSymbols(java.util.Locale.ENGLISH)
            val all = en.weekdays + en.shortWeekdays + en.months + en.shortMonths
            if (all.none { it.isNotEmpty() && day(it) != null }) null
            else java.text.DateFormatSymbols(locale).also { s ->
                fun named(long: Array<String>, short: Array<String>?, now: Array<String>) = Array(now.size) { i ->
                    short?.getOrNull(i)?.let(::day) ?: long.getOrNull(i)?.let(::day) ?: now[i]
                }
                s.weekdays = named(en.weekdays, null, s.weekdays)
                s.shortWeekdays = named(en.weekdays, en.shortWeekdays, s.shortWeekdays)
                s.months = named(en.months, null, s.months)
                s.shortMonths = named(en.months, en.shortMonths, s.shortMonths)
            }
        }

        val bringsMonths by lazy { java.text.DateFormatSymbols(java.util.Locale.ENGLISH).run { months + shortMonths }.any { it.isNotEmpty() && day(it) != null } }

        // f, with the names it brings.
        fun <F : java.text.DateFormat> named(f: F): F {
            symbols?.let { (f as? java.text.SimpleDateFormat)?.dateFormatSymbols = it }
            return f
        }

        // Written in Hebrew letters: its own voice reads them, not the Hebrew one.
        val hebrewLetters: Boolean = whole.values.count { e -> e.texts.any { t -> t.text.any { it in '\u05D0'..'\u05EA' } } } * 2 > whole.size

        // The texts with something filled in, as last said (null for one it has no words for): most are drawn many times.
        private class Said(val he: String, val text: String?)
        private val said = java.util.concurrent.ConcurrentHashMap<String, Said>()

        // Its words for a text of Kav's, given in English and in Hebrew, or null when it has none.
        fun say(en: String, he: String): String? {
            whole[en]?.let { return it.of(he)?.text }
            if (en.isEmpty()) return null
            said[en]?.let { if (it.he == he) return it.text }
            val s = find(en, he)
            if (said.size >= REMEMBERED) said.clear()
            said[en] = Said(he, s)
            return s
        }

        // The same for a name, by its own words alone: a text with something filled in can fit one ("Superbus", "{1}s").
        fun name(en: String, he: String): String? = whole[en]?.of(he)?.text

        private fun find(en: String, he: String): String? {
            var best: Triple<Pattern, Say, Map<Char, String>>? = null
            for (l in listOf(first[en.first()], last[en.last()], last[null])) for ((p, e) in l.orEmpty()) {
                if (best != null && p.own <= best.first.own) break
                val values = p.values(en) ?: continue
                if (p.short && !values.values.all { filledIn(it, he) }) continue
                best = Triple(p, e.of(he)?.takeIf { it.counts(values) } ?: continue, values)
                break
            }
            return best?.let { (_, say, values) -> say.of(if (of.rtl) values.mapValues { leftToRight(it.value) } else values, count) }
        }

        // "From {1}" fits any text that begins with From, so for a text this short what would be filled in has to look it: it
        // is in Kav's Hebrew too, or it's a name or a number rather than an English word.
        private fun filledIn(value: String, he: String) = value.first() !in 'a'..'z' || value in he
    }

    // After Arabic letters "12-15" is drawn "15-12", and "40%", "+3" and "₪8.00" with the sign on the other side: kept to themselves.
    private fun leftToRight(value: String) = if (SIGNED.matches(value)) "\u2066" + value + "\u2069" else value
    private val SIGNED = Regex("(?=.*[-+%₪])[-+%₪0-9.,:/ ]+")

    private const val REMEMBERED = 2000
    private const val SHORT = 12

    // A text with something filled in: parts are its own words, before, between and after what's filled in, slots which
    // of {1} to {9} is filled in after each.
    internal class Pattern private constructor(private val parts: List<String>, private val slots: List<Char>) {
        val own = parts.sumOf { it.length }
        val short = parts.sumOf { p -> p.count(Char::isLetter) } < SHORT
        val first = parts.first().firstOrNull()
        val last = parts.last().lastOrNull()

        // What's filled in in a text, null when the text isn't this one.
        fun values(text: String): Map<Char, String>? {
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
            return values
        }

        companion object {
            // Null when Kav couldn't tell what was filled in: the same number twice, two with nothing between them, or no
            // words of its own.
            fun of(text: String): Pattern? {
                val found = SLOT.findAll(text).toList()
                val slots = found.map { it.groupValues[1][0] }
                val parts = ArrayList<String>()
                var at = 0
                for (f in found) { parts += text.substring(at, f.range.first); at = f.range.last + 1 }
                parts += text.substring(at)
                if (slots.toSet().size != slots.size || parts.drop(1).dropLast(1).any { it.isEmpty() } || parts.none { p -> p.any { it.isLetter() } }) return null
                return Pattern(parts, slots)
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
