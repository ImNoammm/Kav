package uk.noammm.kav.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uk.noammm.kav.ext.Languages

enum class Lang(val code: String, val label: String) {
    EN("en", "English"),
    HE("he", "עברית"),
}

object T {
    // Kav's own language of the two. With an added one (words), what that has no words for is in this.
    var lang by mutableStateOf(Lang.EN)

    // An added language's words (ext/Languages.kt), while one is applied; null with Kav in its own.
    var words by mutableStateOf<Languages.Words?>(null)
    private var wantedWords by mutableStateOf<Languages.Words?>(null)

    // The words being switched to, else those Kav is in now.
    val nextWords: Languages.Words? get() = if (wanted != null) wantedWords else words

    // What Kav's texts are in now, for a key of what's made from them.
    val said: Any get() = words?.let { it to lang } ?: lang

    // The name of the language Kav is in, or is being switched to, in itself.
    val name: String get() = nextWords?.of?.name ?: (wanted ?: lang).label

    var wanted by mutableStateOf<Lang?>(null)
        private set

    fun switchTo(l: Lang, w: Languages.Words?) { wantedWords = w; wanted = if (l == lang && w === words) null else l }

    fun commit() { wanted?.let { lang = it; words = wantedWords; wanted = null } }

    private val own = ThreadLocal<Boolean>()
    private val added: Languages.Words? get() = words?.takeIf { own.get() != true }

    // What block says, in Kav's own language rather than the added one: for a voice that can't read that.
    fun <R> inOwn(block: () -> R): R { own.set(true); try { return block() } finally { own.remove() } }

    operator fun invoke(en: String, he: String): String = added?.say(en, he) ?: own(en, he)

    // In Kav's own language whatever language is added: words that are only ever written in the two (What's new).
    fun own(en: String, he: String): String = if (lang == Lang.HE) he else en

    // Kav's own language is Hebrew: for what there is in Hebrew and in English only. Not the direction, which is rtl.
    val hebrew: Boolean get() = lang == Lang.HE

    val rtl: Boolean get() = added?.of?.rtl ?: hebrew


    // From one place or time to another, the way Kav is read.
    val arrow: String get() = if (rtl) "←" else "→"

    // Between the parts of a list made here, "5 min, 12 min".
    val comma: String get() = if (arabicLetters) "، " else ", "

    // Read from the right in letters that aren't Hebrew ones: after these a sum's sign and a list's comma differ.
    private val arabicLetters: Boolean get() = added?.run { of.rtl && !hebrewLetters } == true

    // A price as Kav makes it, "₪8.00". After Arabic letters its sign would go to the other side.
    fun price(s: String): String = if (arabicLetters) ltr(s) else s

    // Joined letters: spacing them apart or together makes a line that is measured shorter than it is, and it breaks inside a word.
    val joined: Boolean get() = arabicLetters

    // Whether the voice that reads Kav's alerts reads Hebrew names in them.
    val voiceReadsHebrew: Boolean get() = added?.hebrewLetters ?: hebrew

    fun ltr(s: String): String = if (rtl) "\u2066" + s + "\u2069" else s

    // Someone else's text (an extension's, a publisher's name) kept to itself inside Kav's words, so it can't reorder
    // them and they can't reorder it: right to left when it has Hebrew or Arabic in it, so "Wi-Fi זמין" keeps Wi-Fi first
    // for a Hebrew reader; otherwise in the direction of its first letter, so "2 rides" and "°C" keep their order.
    fun iso(s: String): String = (if (s.any { it in '\u0590'..'\u06FF' }) "\u2067" else "\u2068") + s + "\u2069"

    // A count and what it counts, singular for one: count(3, "1 stop", "תחנה אחת", "stops", "תחנות") is "3 stops".
    fun count(n: Long, one: String, oneHe: String, many: String, manyHe: String): String =
        if (n == 1L) invoke(one, oneHe) else invoke("$n $many", "$n $manyHe")

    fun count(n: Int, one: String, oneHe: String, many: String, manyHe: String): String =
        count(n.toLong(), one, oneHe, many, manyHe)

    // Minutes inside a Hebrew sentence, one in words: "בעוד דקה", "בעוד 5 דק׳". after: a letter joined to them, "בדקה", "ב-5 דק׳".
    fun heMin(m: Number, after: String = ""): String =
        if (m.toInt() == 1) after + "דקה" else (if (after.isEmpty()) "" else "$after-") + "$m דק׳"

    val locale: java.util.Locale
        get() = added?.locale ?: java.util.Locale.forLanguageTag(if (hebrew) "he-IL" else "en-GB")

    // For a number with a fraction: "2.0", and "2,0" where the added language writes it so.
    val decimals: java.util.Locale get() = added?.locale ?: java.util.Locale.US

    // A date's words in Kav's language: the names of days and months are the added language's own where it brings them.
    fun dates(pattern: String): java.text.SimpleDateFormat = named(java.text.SimpleDateFormat(pattern, locale))
    fun <F : java.text.DateFormat> named(f: F): F = added?.named(f) ?: f

    // A month by itself or with its year, which some languages write in another form than in a date ("декабрь", "24 декабря").
    fun months(pattern: String): java.text.SimpleDateFormat = dates(if (added?.bringsMonths == true) pattern else pattern.replace('M', 'L'))
}

fun mirrorX(f: Float): Float = if (T.rtl) 1f - f else f
