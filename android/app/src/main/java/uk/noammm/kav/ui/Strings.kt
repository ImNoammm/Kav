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

    fun switchTo(l: Lang) = switchTo(l, words)

    fun switchTo(l: Lang, w: Languages.Words?) { wantedWords = w; wanted = if (l == lang && w === words) null else l }

    fun commit() { wanted?.let { lang = it; words = wantedWords; wanted = null } }

    private val own = ThreadLocal<Boolean>()
    private val added: Languages.Words? get() = words?.takeIf { own.get() != true }

    // What block says, in Kav's own language rather than the added one: for a voice that can't read that.
    fun <R> inOwn(block: () -> R): R { own.set(true); try { return block() } finally { own.remove() } }

    operator fun invoke(en: String, he: String): String = added?.say(en) ?: if (lang == Lang.HE) he else en

    // Kav's own language is Hebrew: for what there is in Hebrew and in English only. Not the direction, which is rtl.
    val hebrew: Boolean get() = lang == Lang.HE

    val rtl: Boolean get() = added?.of?.rtl ?: hebrew


    fun ltr(s: String): String = if (rtl) "\u2066" + s + "\u2069" else s

    // Someone else's text (an extension's, a publisher's name) kept to itself inside Kav's words, so it can't reorder
    // them and they can't reorder it: right to left when it has Hebrew in it, so "Wi-Fi זמין" keeps Wi-Fi first for a
    // Hebrew reader; otherwise in the direction of its first letter, so "2 rides" and "°C" keep their order.
    fun iso(s: String): String = (if (s.any { it in '\u0590'..'\u05FF' }) "\u2067" else "\u2068") + s + "\u2069"

    // A count and what it counts, singular for one: count(3, "1 stop", "תחנה אחת", "stops", "תחנות") is "3 stops".
    fun count(n: Long, one: String, oneHe: String, many: String, manyHe: String): String =
        if (n == 1L) invoke(one, oneHe) else invoke("$n $many", "$n $manyHe")

    fun count(n: Int, one: String, oneHe: String, many: String, manyHe: String): String =
        count(n.toLong(), one, oneHe, many, manyHe)

    val locale: java.util.Locale
        get() = added?.locale ?: java.util.Locale.forLanguageTag(if (hebrew) "he-IL" else "en-GB")

    // A date's words in Kav's language: the names of days and months are the added language's own where it brings them.
    fun dates(pattern: String): java.text.SimpleDateFormat = named(java.text.SimpleDateFormat(pattern, locale))
    fun <F : java.text.DateFormat> named(f: F): F = added?.named(f) ?: f
}

fun mirrorX(f: Float): Float = if (T.rtl) 1f - f else f
