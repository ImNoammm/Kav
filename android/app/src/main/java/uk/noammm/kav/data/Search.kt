package uk.noammm.kav.data

// The timetable shortens "תחנת"/"תחנה" to "ת." ("ת.רכבת חדרה מערב"), so a typed one also stands for the short form.
private val STATION_WORDS = setOf("תחנת", "תחנה")
private fun forms(word: String): List<String> = if (word in STATION_WORDS) listOf(word, "ת") else listOf(word)

fun Net.searchStops(q: String, limit: Int = 60): IntArray {
    val raw = searched(q)
    if (raw.isEmpty()) return IntArray(0)
    val all = raw.split(' ')
    val words = all.filter { !it.all { c -> c.isDigit() } }
    val need = words.ifEmpty { all }
    // As the added language's names are kept for this.
    val added = StopNames.added?.sought(this)?.hay
    val typed = sought(need)
    val whole = "$raw\n"

    val idx = ArrayList<Int>(limit * 4)
    val score = ArrayList<Double>(limit * 4)
    val types = stopType
    // A typed code finds its own stop first, before the stops whose codes only start with it (4156 before 41560-41569).
    val number = need.singleOrNull()?.takeIf { it.all { c -> c.isDigit() } }?.toIntOrNull()
    // Codes are digits alone, so only a word of digits can start one.
    val digits = need.size == 1 && need[0].all { it in '0'..'9' }
    for (i in name.indices) {
        if (types[i] < 0) continue
        if (code[i] == number) { idx.add(i); score.add(-2.0); continue }
        // In Hebrew, else by its English name, else by its name in the added language.
        val sc = matched(hay[i], typed) ?: hayEn.getOrNull(i)?.let { matched(it, typed) } ?: added?.let { matched(it[i], typed) }
        if (sc != null) {
            val hays = listOfNotNull(hay[i], hayEn.getOrNull(i), added?.get(i))
            // The stop of that very name before all that only have it in theirs, or in their town's, and a train station
            // before the stops and streets called by its name.
            val same = hays.any { it.startsWith(whole) }
            val station = types[i] == 2 && hays.any { h -> typed.all { word -> word.any { h.hasWord(it) } } }
            idx.add(i); score.add(if (station) (if (same) -1.5 else -1.0 + sc / 100) else if (same) -0.5 else sc); continue
        }
        if (digits && code[i].toString().startsWith(need[0])) { idx.add(i); score.add(0.5) }
    }
    val ranked = idx.indices.sortedBy { score[it] }.take(limit).map { idx[it] }
    // A bus station's platforms share its code: together, where the first of them ranks, in platform order.
    val group = { s: Int -> if (platform[s].isEmpty() || code[s] <= 0) "#$s" else "${code[s]}" }
    val first = HashMap<String, Int>()
    ranked.forEachIndexed { i, s -> first.putIfAbsent(group(s), i) }
    return ranked.sortedWith(compareBy<Int>(
        { first.getValue(group(it)) }, { platform[it].toIntOrNull() ?: Int.MAX_VALUE }, { platform[it] },
    )).toIntArray()
}

// What the Stops tab searches a stop by: its name, then its town.
internal fun nameAndTown(name: String, town: String): String = searched(name) + "\n" + searched(town)

// A name as the Stops tab compares it with what's typed: without its quotes and dashes, and with the ways one sound is written
// in English alike. The ministry's "Yerushalayim/Yits'hak Navon" is Yitzhak to most, its "Kiriyat Gat" Kiryat.
internal fun searched(s: String): String {
    val out = StringBuilder(s.length)
    for (c in AddedNames.folded(s.lowercase())) {
        val last = if (out.isEmpty()) ' ' else out[out.length - 1]
        when (c) {
            '\'', '"', '`', '\u2018', '\u2019', '\u201C', '\u201D', '\u05F3', '\u05F4' -> continue
            '-', '\u05BE', in '\u2010'..'\u2015', ' ', '\u00A0', '\n', '\t' -> { if (last != ' ') out.append(' '); continue }
        }
        // tz and ts are z, ch and kh h, c k, y i, ei e, and a letter twice is once.
        val l = if (c == 'c') 'k' else if (c == 'y') 'i' else c
        when {
            last == 't' && (l == 's' || l == 'z') -> out[out.length - 1] = 'z'
            last == 'k' && l == 'h' -> out[out.length - 1] = 'h'
            l in 'a'..'z' && l == last || last == 'e' && l == 'i' -> {}
            else -> out.append(l)
        }
    }
    return out.trimEnd().toString()
}

// What's looked for in a name for each word: the word, and for one that stands for the station's short form that too.
private fun sought(words: List<String>): Array<Array<String>> =
    Array(words.size) { i -> forms(words[i]).map { if (it == "ת") "ת." else it }.toTypedArray() }

// Whether a word of the name begins with it.
private fun String.hasWord(w: String): Boolean {
    var i = indexOf(w)
    while (i > 0 && this[i - 1].isLetterOrDigit()) i = indexOf(w, i + 1)
    return i >= 0
}

// How well every word is found in a stop's name and town, the earlier the better; null when one isn't.
private fun matched(h: String, need: Array<Array<String>>): Double? {
    var sc = 0.0
    for (word in need) {
        var at = -1
        for (w in word) { val i = h.indexOf(w); if (i >= 0 && (at < 0 || i < at)) at = i }
        if (at < 0) return null
        sc += if (at == 0) 0.0 else minOf(at, 40) / 100.0
    }
    return sc
}

internal fun searchWords(s: String): List<String> {
    val sb = StringBuilder(s.length)
    for (c in java.text.Normalizer.normalize(AddedNames.folded(s.trim()), java.text.Normalizer.Form.NFD)) {
        if (Character.UnicodeBlock.of(c) == Character.UnicodeBlock.COMBINING_DIACRITICAL_MARKS) continue
        sb.append(if (c.isLetter()) c.lowercaseChar() else if (c.isDigit()) c else ' ')
    }
    return sb.split(' ').filter { it.isNotEmpty() }
}

private val END_DASHES = Regex("[\u2010-\u2015\u05BE]")
private val END_SPACED_DASH = Regex("\\s*-\\s*")
private val END_SPACES = Regex("\\s+")

// An end's name for Net.endKey. Most have no dash and one space between words, and are only cut and trimmed.
internal fun endName(name: String): String {
    val s = name.substringBefore('/')
    val plain = s.indices.none { val c = s[it]; c == '-' || c in '\u2010'..'\u2015' || c == '\u05BE' || (c.isWhitespace() && (c != ' ' || (it > 0 && s[it - 1] == ' '))) }
    return if (plain) s.trim() else s.replace(END_DASHES, "-").replace(END_SPACED_DASH, "-").replace(END_SPACES, " ").trim()
}

// The words with a space before and after each. Plain Hebrew and English, as nearly every name is, have no marks to take
// off, and are written in one go: a start does this for every stop.
internal fun spacedWords(s: String): String {
    if (!s.all { it < '\u0080' || it in 'א'..'ת' }) return searchWords(s).joinToString(" ", " ", " ")
    val out = StringBuilder(s.length + 2).append(' ')
    for (c in s) when {
        c in 'א'..'ת' || c in 'a'..'z' || c in '0'..'9' -> out.append(c)
        c in 'A'..'Z' -> out.append(c + 32)
        out[out.length - 1] != ' ' -> out.append(' ')
    }
    if (out.length == 1 || out[out.length - 1] != ' ') out.append(' ')
    return out.toString()
}

// A name and, when it has quotes, it again without them: רש"י is typed רשי by most, as Yits'hak is Yitshak.
internal fun quoteless(s: String): String = if (s.none { it in QUOTES }) s else s + " " + s.filterNot { it in QUOTES }
private const val QUOTES = "'\"`\u2018\u2019\u201C\u201D\u05F3\u05F4"

// Every typed word has to start a word of the name, code or mode.
fun Net.stopsMatching(q: String, at: Pair<Double, Double>?, modeName: (Int) -> String): List<Int> {
    val need = searchWords(q).map { w -> forms(w).map { " $it" } }
    if (need.isEmpty()) return emptyList()
    val words = stopWords
    val added = StopNames.added?.sought(this)?.words
    val types = stopType
    val modes = HashMap<Int, String>()
    val codes = HashSet<Int>()
    val hits = ArrayList<Int>()
    for (i in words.indices) {
        if (types[i] < 0) continue
        val mode = modes.getOrPut(types[i]) { spacedWords(modeName(types[i])) }
        if (need.all { f -> f.any { words[i].contains(it) || mode.contains(it) || added?.get(i)?.contains(it) == true } } && (code[i] <= 0 || codes.add(code[i]))) hits.add(i)
    }
    if (at == null) return hits.sortedBy { name[it] }.take(4)
    val (la, lo) = at
    fun sq(i: Int) = (la - lat[i]) * (la - lat[i]) + (lo - lon[i]) * (lo - lon[i])
    // The nearest four, by name where two are as near, kept as they go by: one letter matches ten thousand.
    val near = ArrayList<Int>(5)
    for (i in hits) {
        val d = sq(i)
        if (near.size == 4 && d > sq(near[3])) continue
        var k = near.size
        while (k > 0 && (d < sq(near[k - 1]) || (d == sq(near[k - 1]) && name[i] < name[near[k - 1]]))) k--
        near.add(k, i)
        if (near.size > 4) near.removeAt(4)
    }
    return near.sortedWith(compareBy({ Math.round(uk.noammm.kav.ui.metres(la, lo, lat[it], lon[it])) }, { name[it] }))
}

// Tel Aviv's weekend lines' operator as the timetable names it (tools/export_web_bundle.py), and what riders type for
// them, which finds their lines too.
const val NAIM_NAME = "נעים בסופ״ש"
const val NAIM_WORDS = "na'im naim basofash נעים בסופ״ש בסופ\"ש בסופש"

internal val sababusColors = mapOf(
    "סבבוס לבן" to "White", "סבבוס כחול" to "Blue", "סבבוס אדום" to "Red", "סבבוס ירוק" to "Green",
)

// What Kav calls a line by, before its number.
private val LINE_WORDS = listOf("קו", "line", "خط", "линия").map(::searched)

// Every typed word is in the line's number or name, or in one of its two ends or their towns, in Hebrew, English and the
// added language, written as the Stops tab compares them (searched).
fun Net.searchRoutes(q: String, types: IntArray = intArrayOf()): IntArray {
    // "Line 5", as Kav itself calls it, is line 5.
    val words = searched(q).split(' ').filter { it.isNotEmpty() }
    val need = words.filterIndexed { i, w -> w !in LINE_WORDS || words.getOrNull(i + 1)?.first()?.isDigit() != true }
    val digits = BooleanArray(need.size) { need[it].all(Char::isDigit) }
    val added = StopNames.added?.sought(this)?.hay
    val hays = arrayOf(hay, hayEn, added ?: emptyArray())
    val out = ArrayList<Int>(256)
    val seen = java.util.BitSet(nRoutes)
    for (r in rShort.indices) {
        if (types.isNotEmpty() && rType[r] !in types) continue
        if (need.isNotEmpty()) {
            // A number is a line number: the long names carry codes like "-10" that would match half the country. Or one in an
            // end's name, typed with the word before or after it ("Floor 6", "117 Street").
            val h = routeWords[r]
            val number = routeNumber[r]
            fun inEnds(w: String) = routeEnds[2 * r] >= 0 && hays.any { it.isNotEmpty() && (w in it[routeEnds[2 * r]] || w in it[routeEnds[2 * r + 1]]) }
            if (!need.indices.all {
                if (digits[it]) number.startsWith(need[it]) || it > 0 && inEnds(need[it - 1] + " " + need[it]) ||
                    it < need.lastIndex && inEnds(need[it] + " " + need[it + 1])
                else h.contains(need[it]) || inEnds(need[it])
            }) continue
        }
        if (seen[routeSame[r]]) continue
        seen.set(routeSame[r])
        out.add(r)
    }
    return out.toIntArray()
}

fun Net.representativeTrip(route: Int): Int {
    var best = -1; var bestLen = -1
    for (t in tripsOf(route)) {
        val len = tripStart[t + 1] - tripStart[t]
        if (len > bestLen) { bestLen = len; best = t }
    }
    return best
}

// Stops no trip serves are left out of every list. The national timetable still names some; stopType is -1 for them.
fun Net.nearestStops(la: Double, lo: Double, k: Int = 24, radius: Double = 2500.0): List<Pair<Int, Double>> {
    val out = ArrayList<Pair<Int, Double>>(k * 4)
    val types = stopType
    val dLat = radius / 111_000.0 + 0.001
    val dLon = dLat / kotlin.math.cos(Math.toRadians(la)).coerceAtLeast(0.2)
    for (i in lat.indices) {
        if (types[i] < 0) continue
        if (kotlin.math.abs(lat[i] - la) > dLat || kotlin.math.abs(lon[i] - lo) > dLon) continue
        val d = uk.noammm.kav.ui.metres(la, lo, lat[i], lon[i])
        if (d < radius) out.add(i to d)
    }
    return out.sortedBy { it.second }.take(k)
}

// The stops a town is known by, for a search nothing is typed in yet: up to three of its train stations, then its
// busiest stops, one a name, the busiest of each name standing for it. The town is the one of the stop nearest the
// point; with no point, or no stop within 5 km of it, the whole country's. The timetable gives train stations no town,
// so such a stop is in the town of the nearest stop that has one. The town's index (-1 for the country) and the stops.
fun Net.placesAround(at: Pair<Double, Double>?, most: Int = 6): Pair<Int, List<Int>> {
    fun named(s: Int) = city.getOrElse(cityOf[s]) { "" }.isNotBlank()
    fun townNear(la: Double, lo: Double, radius: Double) =
        nearestStops(la, lo, 8, radius).firstOrNull { named(it.first) }?.let { cityOf[it.first] } ?: -1
    val town = at?.let { (la, lo) -> townNear(la, lo, 5000.0) } ?: -1
    val types = stopType
    val total = HashMap<String, Int>()
    val busiest = HashMap<String, Int>()
    for (s in 0 until nStops) {
        if (types[s] < 0 || (town >= 0 && (if (named(s)) cityOf[s] else townNear(lat[s], lon[s], 1500.0)) != town)) continue
        val key = name[s]
        val runs = dStart[s + 1] - dStart[s]
        total[key] = (total[key] ?: 0) + runs
        val best = busiest[key]
        if (best == null || runs > dStart[best + 1] - dStart[best]) busiest[key] = s
    }
    val byRuns = busiest.entries.sortedByDescending { total.getValue(it.key) }.map { it.value }
    val trains = byRuns.filter { types[it] == 2 }.take(3)
    return town to (trains + byRuns.filter { it !in trains }).take(most)
}
