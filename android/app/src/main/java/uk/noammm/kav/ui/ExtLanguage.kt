package uk.noammm.kav.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.noammm.kav.Prefs
import uk.noammm.kav.ext.ExtApp
import uk.noammm.kav.ext.Hub
import uk.noammm.kav.ext.Languages
import uk.noammm.kav.ext.SafeMode
import uk.noammm.kav.ext.Screens

// Kav's languages as Settings and setup offer them: its own two, then the rider's added ones (ext/Languages.kt), each by
// its name in itself. own: Kav's own, null for an added one.
internal class LanguageChoice(val own: Lang?, val added: Screens.Language?, val chosen: Boolean) {
    val label get() = added?.name ?: own!!.label
}

@Composable
internal fun languageChoices(): List<LanguageChoice> {
    val app = LocalContext.current.applicationContext
    val tick = ExtUi.tick
    // The one Kav is in from the first frame; the rest once the registry is read, which with nothing added it never is.
    var added by remember { mutableStateOf(listOfNotNull(T.nextWords?.of)) }
    LaunchedEffect(tick) {
        if (!SafeMode.active && ExtApp.dir(app).isDirectory) added = withContext(Dispatchers.IO) {
            runCatching {
                val hub = ExtApp.hub(app)
                hub.registry.installed.filter { it.problem.isEmpty() && hub.blocked(it) == null }.mapNotNull(Screens::languageOf)
            }.getOrDefault(emptyList())
        }
    }
    val own = T.wanted ?: T.lang
    val words = T.nextWords
    return Presets.languagesFrom(T.lang).map { LanguageChoice(it, null, words == null && it == own) } +
        added.map { LanguageChoice(null, it, words?.of?.identity == it.identity) }
}

// Under an added language: which of Kav's own shows for what it has no words for.
@Composable
internal fun OwnLanguageRow(ctx: Context) {
    val words = T.nextWords ?: return
    SectionHeader(T("For anything not translated", "לכל מה שלא תורגם"))
    KavSegmented(Lang.entries.map { it.label }, selected = Lang.entries.indexOf(T.wanted ?: T.lang),
        onSelect = { i -> val l = Lang.entries[i]; T.switchTo(l, words); Prefs.setLang(ctx, l) })
}

// The rider's choice in Language and time. An added language leaves Kav's own as it was, for what isn't translated.
internal fun chooseLanguage(ctx: Context, c: LanguageChoice) {
    val app = ctx.applicationContext
    c.own?.let { Prefs.setLang(app, it) }
    // Kav in its own language with none added: nothing of the extensions is opened for it.
    if (c.own != null && Screens.language == null && last?.isActive != true) return T.switchTo(c.own, null)
    choose {
        val hub = withContext(Dispatchers.IO) { ExtApp.hub(app) }
        apply(app, hub, c.added?.identity, c.own ?: T.wanted ?: T.lang)
    }
}

// A language applied, every other one switched off; with null, Kav's own again.
internal fun applyLanguage(ctx: Context, hub: Hub, identity: String?) = choose { apply(ctx.applicationContext, hub, identity, T.wanted ?: T.lang) }

// One at a time, the last tap's: one still reading its words when the rider taps another is dropped. In a scope of its
// own, so closing the screen right after a tap never leaves a choice half made.
private val choosing = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private var last: Job? = null
private fun choose(block: suspend () -> Unit) { last?.cancel(); last = choosing.launch { block() } }

// Its words are read first: when they can't be, nothing changes. The rest is done in one go on the main thread, the choice
// kept before its switch tells every screen to look again (switchOn).
private suspend fun apply(app: Context, hub: Hub, identity: String?, own: Lang) {
    val dir = ExtApp.dir(app)
    val l = identity?.let(hub.registry::get)?.let(Screens::languageOf)
    val words = l?.let { withContext(Dispatchers.IO) { Languages.load(dir, it) } }
    if (identity != null && words == null) return
    for (o in Languages.toSwitchOff(hub.registry.installed, identity)) hub.setEnabled(o, false)
    Screens.chooseLanguage(dir, l)
    // Safe mode shows none; the choice is there once it's off.
    T.switchTo(own, words.takeIf { !SafeMode.active })
    if (identity != null) switchOn(app, hub, identity, true)
    else {
        ExtShown.publish()
        Thread({ runCatching { ExtShown.refresh(app) } }, "kav-ext-screens").start()
        ExtUi.changed()
    }
}
