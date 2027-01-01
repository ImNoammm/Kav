package uk.noammm.kav.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import uk.noammm.kav.data.MapFile
import kotlin.math.hypot

enum class Look { DARK, OLED, LIGHT }

object K {
    var look by mutableStateOf(Look.DARK)
    // Settings' System look: look is the one the phone's dark theme gives (Prefs.lookOf), and changes with it.
    var followsSystem by mutableStateOf(false)
    val light get() = look == Look.LIGHT
    var liquid by mutableStateOf(false)

    // Colour roles, one meaning each. Cards stand off the page by their own shade and a hairline, never a white ring.
    var bg by mutableStateOf(Color(0xFF101012))
    // Cards and grouped lists.
    var surface by mutableStateOf(Color(0xFF1C1C1F))
    // Sheets, floating panels and menus.
    var surfaceRaised by mutableStateOf(Color(0xFF26262A))
    // A control's fill: chips, secondary buttons, fields; strong while pressed or emphasised.
    var fill by mutableStateOf(Color(0x14FFFFFF))
    var fillStrong by mutableStateOf(Color(0x24FFFFFF))
    // Hairlines between rows and around cards: see-through on the dark looks, solid on the light one (black at 9 % on
    // the page), where outlines are compared by their solid shade.
    var separator by mutableStateOf(Color(0x1FFFFFFF))
    var text by mutableStateOf(Color(0xFFF5F5F7))
    var textSecondary by mutableStateOf(Color(0xFFC7C7CE))
    // Placeholders, captions and anything disabled: never essential text.
    var textTertiary by mutableStateOf(Color(0xFF9C9CA5))
    var surface2 by mutableStateOf(Color(0xFF2B2B30))
    var surface3 by mutableStateOf(Color(0xFF343439))
    var surface4 by mutableStateOf(Color(0xFF44444A))
    var borderStrong by mutableStateOf(Color(0xFF74747D))
    var sunken by mutableStateOf(Color(0xFF19191C))

    // Other names for the roles above, as some screens call them.
    val surface1 get() = surface
    val border get() = separator
    val dim get() = textTertiary
    val muted get() = textSecondary
    val plate get() = fill
    val plateStrong get() = fillStrong
    val badgePlate get() = surface3
    val co2Pill get() = surface2

    // The corners: Kav's own, or a theme's while one sets them (applyTheme).
    private var corners by mutableStateOf<uk.noammm.kav.ext.Looks.Corners?>(null)
    val rCard get() = corners?.get("card")?.dp ?: 22.dp
    // A sheet's top corners, and a full-screen dialog's.
    val rSheet get() = corners?.get("sheet")?.dp ?: 28.dp
    // Photo and glyph tiles in rows, and small blocks inside a card.
    val rTile get() = corners?.get("tile")?.dp ?: 12.dp
    // Line plates.
    val rBadge get() = corners?.get("badge")?.dp ?: 8.dp
    // Every control: buttons, chips, segmented controls, fields, icon buttons. Round ends, or a theme's corner.
    val capsule get() = corners?.get("control")?.let { RoundedCornerShape(it.dp) } ?: RoundEnds
    private val RoundEnds = RoundedCornerShape(percent = 50)
    // A floating control's corner, given half its height: round ends, or a theme's control corner.
    fun pill(half: Dp) = corners?.get("control")?.dp ?: half

    // The font text is drawn in: a font pack's or a theme's while one sets it (applyTheme), else ownFont, the rider's
    // choice of Kav's own, Open Sans, or the phone's (phoneFont), which goes over a theme's as a font pack does.
    var ownFont by mutableStateOf(OpenSans)
    var font by mutableStateOf<androidx.compose.ui.text.font.FontFamily?>(OpenSans)
        private set
    // How a theme outlines cards and controls (Looks.OUTLINES); null is Kav's own outlines.
    var outline by mutableStateOf<String?>(null)
        private set
    // The colors a theme draws Kav's own map in, in the chosen look (MapFile.toned); null is Kav's own map.
    var mapTone by mutableStateOf<uk.noammm.kav.ext.Looks.MapTone?>(null)
        private set
    // A theme's pictures for some of Kav's parts (Skin.kt), in every look; null is Kav's own parts.
    var skin by mutableStateOf<Skin?>(null)
        private set

    // Interaction and selection only: filled primary buttons, chosen chips, switches, links. Setting it sets the rider's
    // own (Settings' color); a theme's, while one sets it, is what's drawn (applyTheme).
    private var ownAccent by mutableStateOf(DefaultAccent)
    private var themeAccent by mutableStateOf<Color?>(null)
    var accent: Color
        get() = themeAccent ?: ownAccent
        set(v) { ownAccent = v }
    // Accents are always pale, so text on them stays dark in every look.
    val onAccent get() = if (light) text else bg
    // The accent as text and links. In the light look a pale accent is deepened until it reads at 4.5:1 on the page,
    // which is a little darker than the cards.
    val accentInk: Color get() = if (light) readable(accent, bg) else accent
    // A line with no color of its own down a page, as on the map above it (MapInk.route).
    val route get() = accentInk
    val live get() = accent
    var routeIdle by mutableStateOf(Color(0xFF7E7E87))
    var problem by mutableStateOf(Color(0xFFE7C17A))
    var critical by mutableStateOf(Color(0xFFEE929A))
    // Green for a time or position measured live, and nothing else.
    var realtime by mutableStateOf(Color(0xFF22E574))
    val scheduled get() = textSecondary

    val gap1 = 4.dp; val gap2 = 8.dp; val gap3 = 12.dp
    val gap4 = 16.dp; val gap5 = 20.dp; val gap6 = 24.dp; val gap8 = 32.dp

    val type = KType
    // Bus line badges in Kav's look or the strip, as chosen in Settings; a theme's choice, while one makes it, is what's
    // drawn (applyTheme).
    private var ownBadges by mutableStateOf(LineBadgeAppearance.KAV)
    private var themeBadges by mutableStateOf<LineBadgeAppearance?>(null)
    var lineBadgeAppearance: LineBadgeAppearance
        get() = themeBadges ?: ownBadges
        set(v) { ownBadges = v }

    // Changes of look for KavTheme to fade to (ThemeFade), in the order they're made: Settings' look, glass and colour presets are
    // made through it. from: where the rider tapped for it, in root coordinates, for one that spreads from there instead of fading.
    val restyles = androidx.compose.runtime.mutableStateListOf<Restyle>()
    fun restyle(from: Offset? = null, change: () -> Unit) { restyles += Restyle(from, change) }
    fun makeRestyles() { while (restyles.isNotEmpty()) restyles.removeAt(0).change() }
    // The last look still covers all of the new one: Android's own bars keep theirs with it.
    var covered by mutableStateOf(false)

    // Every colour has to be set for every look, or a switch leaves strays from the last one (Palette has them all).
    // A theme the rider chose gives the colours, the accent, the line badges, the corners, the font, the outlines and the
    // skin it sets, except on Kav's protected surfaces (ExtLook).
    fun applyTheme(chosen: Look) {
        look = chosen
        themeAccent = ExtLook.accentFor(chosen)
        themeBadges = ExtLook.badges()
        corners = ExtLook.corners()
        font = ExtLook.font() ?: ownFont
        outline = ExtLook.outline()
        mapTone = ExtLook.mapTone(chosen)
        skin = ExtLook.skin()
        val p = ExtLook.paletteFor(chosen)
        bg = p.bg; surface = p.surface; surfaceRaised = p.surfaceRaised
        fill = p.fill; fillStrong = p.fillStrong; separator = p.separator
        text = p.text; textSecondary = p.textSecondary; textTertiary = p.textTertiary
        surface2 = p.surface2; surface3 = p.surface3; surface4 = p.surface4
        borderStrong = p.borderStrong; sunken = p.sunken; routeIdle = p.routeIdle
        problem = p.problem; critical = p.critical; realtime = p.realtime
    }
}

// A look's colours: K's, as applyTheme sets them, and a shared trip's card's, which is drawn in its link's look whatever
// the app's is (LocalLook).
class Palette(
    val bg: Color, val surface: Color, val surfaceRaised: Color,
    val fill: Color, val fillStrong: Color, val separator: Color,
    val text: Color, val textSecondary: Color, val textTertiary: Color,
    val surface2: Color, val surface3: Color, val surface4: Color,
    val borderStrong: Color, val sunken: Color, val routeIdle: Color,
    val problem: Color, val critical: Color, val realtime: Color,
)

fun palette(look: Look): Palette = when (look) {
    Look.DARK -> Palette(
        bg = Color(0xFF101012), surface = Color(0xFF1C1C1F), surfaceRaised = Color(0xFF26262A),
        fill = Color(0x14FFFFFF), fillStrong = Color(0x24FFFFFF), separator = Color(0x1FFFFFFF),
        text = Color(0xFFF5F5F7), textSecondary = Color(0xFFC7C7CE), textTertiary = Color(0xFF9C9CA5),
        surface2 = Color(0xFF2B2B30), surface3 = Color(0xFF343439), surface4 = Color(0xFF44444A),
        borderStrong = Color(0xFF74747D), sunken = Color(0xFF19191C), routeIdle = Color(0xFF7E7E87),
        problem = Color(0xFFE7C17A), critical = Color(0xFFEE929A), realtime = Color(0xFF22E574),
    )
    Look.OLED -> Palette(
        bg = Color(0xFF000000), surface = Color(0xFF0E0E10), surfaceRaised = Color(0xFF17171A),
        fill = Color(0x1AFFFFFF), fillStrong = Color(0x29FFFFFF), separator = Color(0x29FFFFFF),
        text = Color(0xFFF5F5F7), textSecondary = Color(0xFFC7C7CE), textTertiary = Color(0xFF9C9CA5),
        surface2 = Color(0xFF1C1C1F), surface3 = Color(0xFF26262A), surface4 = Color(0xFF38383E),
        borderStrong = Color(0xFF6C6C75), sunken = Color(0xFF000000), routeIdle = Color(0xFF7E7E87),
        problem = Color(0xFFE7C17A), critical = Color(0xFFEE929A), realtime = Color(0xFF22E574),
    )
    Look.LIGHT -> Palette(
        bg = Color(0xFFF2F2EF), surface = Color(0xFFFFFFFF), surfaceRaised = Color(0xFFFFFFFF),
        fill = Color(0x0D000000), fillStrong = Color(0x17000000), separator = Color(0xFFDCDCD9),
        text = Color(0xFF16161A), textSecondary = Color(0xFF494951), textTertiary = Color(0xFF6F6F78),
        surface2 = Color(0xFFE6E6E2), surface3 = Color(0xFFD9D9D5), surface4 = Color(0xFFC3C3BF),
        borderStrong = Color(0xFF97979F), sunken = Color(0xFFEAEAE6), routeIdle = Color(0xFFA6A6AE),
        problem = Color(0xFF9A6A00), critical = Color(0xFFB3424E), realtime = Color(0xFF007F36),
    )
}

// The look a part of the screen is drawn in where it isn't the app's: a shared trip's card, in its link's.
val LocalLook = staticCompositionLocalOf<Palette?> { null }

// Whether what's drawn is in a box of K.fill. A theme's fill can be solid, and a button of the same color wouldn't be seen
// in it: there it takes the stronger one (controlFill).
val LocalOnFill = androidx.compose.runtime.compositionLocalOf { false }
internal val controlFill: Color @Composable @ReadOnlyComposable get() = if (LocalOnFill.current) K.fillStrong else K.fill

// K's colours for what a shared trip's card shows as the rest of the app does (a route's strip): the card's own look
// inside it, K's everywhere else.
object Ink {
    val bg: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.bg ?: K.bg
    val fill: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.fill ?: K.fill
    val text: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.text ?: K.text
    val textSecondary: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.textSecondary ?: K.textSecondary
    val textTertiary: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.textTertiary ?: K.textTertiary
    val surface4: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.surface4 ?: K.surface4
    val borderStrong: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.borderStrong ?: K.borderStrong
    val problem: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.problem ?: K.problem
    val critical: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.critical ?: K.critical
    val muted: Color @Composable @ReadOnlyComposable get() = textSecondary
    val badgePlate: Color @Composable @ReadOnlyComposable get() = LocalLook.current?.surface3 ?: K.badgePlate
}

// What Kav draws on a map (routes, stops, markers, vehicles and the rider) in colours made for the map under it, while the
// rest of the screen keeps the app's look. Kav's own map goes with the app's look, so it keeps the app's colours;
// OpenFreeMap's light maps (Liberty, Bright) take the light look's, and its dark ones and the satellite photos a dark
// look's: the app's own, or the dark look's when the app is light. Where a map's own colours would still swallow some of
// them, those are deepened or lightened until each reads at 3:1 there (inksFor). MapInkFollower keeps it on the map chosen.
object MapInk {
    var bg by mutableStateOf(Color(0xFF101012))
    var text by mutableStateOf(Color(0xFFF5F5F7))
    var textSecondary by mutableStateOf(Color(0xFFC7C7CE))
    var routeIdle by mutableStateOf(Color(0xFF7E7E87))
    var problem by mutableStateOf(Color(0xFFE7C17A))
    var critical by mutableStateOf(Color(0xFFEE929A))
    var realtime by mutableStateOf(Color(0xFF22E574))
    val muted get() = textSecondary
    // Whether the map under it is a light one.
    val light get() = bg.luminance() > .5f
    // The app's accent, deepened on a light map until it reads there, as on the light look's pages.
    val accent: Color get() = if (light) readable(K.accent, bg) else K.accent
    val route get() = accent
    // The colours its images are drawn in (markers, vehicles and the rider), which change halfway through a change of map
    // rather than at each step of it, where each step would be another image.
    var icons by mutableStateOf(Inks(bg, text, textSecondary, routeIdle, problem, critical, realtime))
    val iconsLight get() = icons.bg.luminance() > .5f
    val iconAccent: Color get() = if (iconsLight) readable(K.accent, icons.bg) else K.accent

    fun lookFor(type: MapFile.Type, app: Look): Look = when (type) {
        MapFile.Type.STANDARD -> app
        MapFile.Type.LIBERTY, MapFile.Type.BRIGHT, MapFile.Type.GOVMAP -> Look.LIGHT
        else -> if (app == Look.LIGHT) Look.DARK else app
    }

    internal fun inksFor(type: MapFile.Type, app: Look): Inks {
        val base = inks(palette(lookFor(type, app)))
        return when (type) {
            // Their water and woods are mid tones: the driven road and the vehicles' colours deepened to read there too.
            MapFile.Type.LIBERTY, MapFile.Type.BRIGHT, MapFile.Type.GOVMAP -> base.copy(
                routeIdle = Color(0xFF65656A), problem = Color(0xFF895E00), realtime = Color(0xFF007632),
                critical = Color(0xFFAF414C),
            )
            // Its blue grey ground swallows the dark looks' grey: a lighter one for the driven road.
            MapFile.Type.FIORD -> base.copy(routeIdle = Color(0xFFA3A3AA))
            else -> base
        }
    }

    data class Inks(
        val bg: Color, val text: Color, val textSecondary: Color, val routeIdle: Color, val problem: Color,
        val critical: Color, val realtime: Color,
    )
    internal fun inks(p: Palette) = Inks(p.bg, p.text, p.textSecondary, p.routeIdle, p.problem, p.critical, p.realtime)
    internal fun now() = Inks(bg, text, textSecondary, routeIdle, problem, critical, realtime)

    // Partway from a's colours to b's, at t.
    internal fun set(a: Inks, b: Inks, t: Float) {
        bg = lerp(a.bg, b.bg, t); text = lerp(a.text, b.text, t); textSecondary = lerp(a.textSecondary, b.textSecondary, t)
        routeIdle = lerp(a.routeIdle, b.routeIdle, t); problem = lerp(a.problem, b.problem, t)
        critical = lerp(a.critical, b.critical, t); realtime = lerp(a.realtime, b.realtime, t)
    }
}

// A new map's colours come over 300 ms, as the map itself fades to the new one; a new look's come at once, under the
// screen's own fade (ThemeFade).
@Composable
private fun MapInkFollower() {
    val app = K.look
    val type = MapFile.type
    var shown by remember { mutableStateOf<Look?>(null) }
    LaunchedEffect(app, type) {
        val to = MapInk.inksFor(type, app)
        val sameLook = shown == app
        shown = app
        if (!sameLook) { MapInk.set(to, to, 1f); MapInk.icons = to; return@LaunchedEffect }
        val from = MapInk.now()
        Animatable(0f).animateTo(1f, tween(300)) {
            MapInk.set(from, to, value)
            if (value >= .5f && MapInk.icons !== to) MapInk.icons = to
        }
    }
}

// A colour made dark enough to read at 4.5:1 on a background, for text in a colour chosen to look pale.
fun readable(c: Color, on: Color): Color {
    var out = c
    var t = 0f
    while (contrast(out, on) < 4.5f && t < .9f) {
        t += .05f
        out = lerp(c, Color.Black, t)
    }
    return out
}

// The type roles, seven in all. Weight carries hierarchy before size; nothing in the interface is under 12 sp. All in
// Kav's own type, or a theme's font.
object KType {
    // None between Arabic letters, Kav's own or a stop's name (T.joined).
    private fun spaced(by: Float) = if (T.joined || uk.noammm.kav.data.StopNames.wanted == uk.noammm.kav.data.NameLanguage.ARABIC) 0.sp else by.sp

    // Top-level titles, and a trip's duration.
    val largeTitle get() = TextStyle(fontFamily = K.font, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = spaced(-.4f), color = K.text)
    // Pushed screens' and sheets' titles.
    val title get() = TextStyle(fontFamily = K.font, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = spaced(-.2f), color = K.text)
    // A card's title, the key line of a card.
    val headline get() = TextStyle(fontFamily = K.font, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = K.text)
    // Row titles, paragraphs, field text.
    val body get() = TextStyle(fontFamily = K.font, fontSize = 16.sp, lineHeight = 22.sp, color = K.text)
    // Button labels and values that stand out.
    val bodyStrong get() = TextStyle(fontFamily = K.font, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = K.text)
    // A row's second line, chips, notes, footers.
    val subhead get() = TextStyle(fontFamily = K.font, fontSize = 14.sp, lineHeight = 20.sp, color = K.textSecondary)
    // Section headers, tab labels, captions under icons.
    val caption get() = TextStyle(fontFamily = K.font, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = spaced(.2f), color = K.textSecondary)
    // A section's title over its card (SectionHeader, InfoHeader): read as a title, not a footnote.
    val header get() = TextStyle(fontFamily = K.font, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = K.textSecondary)
}

// Figures of one width, for times and counts that change in place without the line jumping.
val TextStyle.tabular get() = copy(fontFeatureSettings = "tnum")

// Words that may take two lines: broken into even ones, with no word alone on the last.
val TextStyle.even get() = copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading)

// Words in a room that doesn't grow with the phone's text size: theirs stops at the largest that fits.
@Composable
fun TextUpTo(scale: Float, content: @Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
        androidx.compose.ui.unit.Density(density.density, density.fontScale.coerceAtMost(scale)), content = content)
}

// A stop's name that may break after its slash. Android doesn't break there before a Hebrew letter, and where there was little
// room it cut the word after it in two ("הנחו" and "שת").
val String.slashBreaks get() = replace("/", "/\u200B")

object Shown {
    var co2 by mutableStateOf(false)
    var accessibility by mutableStateOf(true)
    var fareProfile by mutableStateOf(uk.noammm.kav.data.FareProfile.REGULAR)
    var twelveHour by mutableStateOf(false)
    // Paying on Home and on each ride; off, Kav shows nothing about paying (as before 4.3.2).
    var payments by mutableStateOf(true)
    // A popup and a dot on Settings when a new version is out. Off for riders who update another way, as with Obtainium.
    var updatePrompts by mutableStateOf(true)
    // Usual lateness beside timetable-only times on a line's stop card.
    var usualLate by mutableStateOf(true)
    // A trip goes on in a small window when the rider leaves Kav.
    var smallWindow by mutableStateOf(true)
}

// Times in tabular figures of the system font.
val Mono get() = TextStyle(fontFamily = K.font, fontSize = 12.sp, color = K.muted).tabular

private fun scheme() = (if (K.light) lightColorScheme() else darkColorScheme()).copy(
    primary = K.text, onPrimary = K.bg,
    primaryContainer = K.surface3, onPrimaryContainer = K.text,
    inversePrimary = K.surface4,
    secondary = K.muted, onSecondary = K.bg,
    secondaryContainer = K.surface2, onSecondaryContainer = K.text,
    tertiary = K.muted, onTertiary = K.bg,
    tertiaryContainer = K.surface2, onTertiaryContainer = K.text,
    background = K.bg, onBackground = K.text,
    surface = K.bg, onSurface = K.text,
    surfaceVariant = K.surface3, onSurfaceVariant = K.muted,
    surfaceTint = K.surface3,
    inverseSurface = K.muted, inverseOnSurface = K.bg,
    surfaceContainerLowest = K.bg, surfaceContainerLow = K.sunken,
    surfaceContainer = K.surface, surfaceContainerHigh = K.surfaceRaised,
    surfaceContainerHighest = K.surface3,
    outline = K.separator, outlineVariant = K.separator,
    error = K.critical, onError = K.bg,
    errorContainer = K.surface3, onErrorContainer = K.critical,
)

// The longest the picture of the last look stands, for the maps on the screen to come in the new one: without them the panes turned
// first and the map after them.
private const val MAPS_TURN_MS = 2_000L

class Restyle(val from: Offset?, val change: () -> Unit)

// How far a circle around from has to reach to cover all of size: to its farthest corner.
internal fun reach(from: Offset, size: Size): Float =
    hypot(maxOf(from.x, size.width - from.x), maxOf(from.y, size.height - from.y))

// A new look comes in over the last: the screen as it stands is drawn once into a picture, the change is made under it,
// and the picture fades out, or, for a look the rider tapped, opens in a circle that grows from the tap. Nothing more is
// drawn on any other frame. Only looks picked where no live map shows open in a circle: a map takes a moment to come in
// the new colours, which the picture waits for (MapStill.turning) and a circle would show.
@Composable
private fun ThemeFade(content: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer()
    val frozen = rememberGraphicsLayer().apply { compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen }
    var recording by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<ImageBitmap?>(null) }
    val fade = remember { Animatable(0f) }
    // Where the circle grows from; null for a fade.
    var from by remember { mutableStateOf<Offset?>(null) }
    val density = LocalDensity.current
    // One at a time: a change asked for while the picture stands is made under it as well, and one asked for while it goes begins
    // once it has gone, from the whole screen.
    suspend fun turn() {
        val until = android.os.SystemClock.uptimeMillis() + MAPS_TURN_MS
        try {
            // The next frame draws the screen into the layer as it goes.
            recording = true
            withFrameNanos {}
            withFrameNanos {}
            held = runCatching { layer.toImageBitmap() }.getOrNull()
            recording = false
            // A map on its own surface left a hole in the picture: its still goes in it, and the two go as one. One of now: the last
            // may be of the look before.
            if (MAP_ON_SURFACE && MapStills.shown.isNotEmpty()) held = held?.let { picture ->
                withTimeoutOrNull(400) { MapStills.shown.toList().forEach { it.again() } }
                frozen.record(density, LayoutDirection.Ltr, IntSize(picture.width, picture.height)) {
                    drawImage(picture)
                    with(MapStills) { drawUnder(Offset.Zero, bare = false) }
                }
                runCatching { frozen.toImageBitmap() }.getOrNull()
            }
            from = K.restyles.singleOrNull()?.from
            fade.snapTo(1f)
            K.covered = held != null && from == null
            // A map draws its own glass in the new look sooner than the window shows the picture over it: that first.
            if (held != null && MapStills.shown.isNotEmpty()) repeat(2) { withFrameNanos {} }
            K.makeRestyles()
            // The maps in front take a moment to come in the new look: all of the screen turns with them.
            if (K.covered && MapStills.shown.isNotEmpty()) withTimeoutOrNull(until - android.os.SystemClock.uptimeMillis()) {
                do {
                    K.makeRestyles()
                    repeat(2) { withFrameNanos {} }
                    snapshotFlow { K.restyles.isNotEmpty() || MapStills.shown.none { it.turning() } }.first { it }
                } while (K.restyles.isNotEmpty())
            }
            MapStills.shown.forEach { it.late = it.turning() }
            K.covered = false
            if (held != null) fade.animateTo(0f, if (from == null) tween(300, easing = LinearOutSlowInEasing)
                else tween(380, easing = FastOutSlowInEasing))
        } catch (e: kotlinx.coroutines.CancellationException) {
            K.makeRestyles()
            throw e
        } finally {
            recording = false
            K.covered = false
            held = null
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            snapshotFlow { K.restyles.isNotEmpty() }.first { it }
            turn()
        }
    }
    // What's left of the last look, over the new one.
    fun DrawScope.last() {
        val picture = held ?: return
        val tap = from
        if (tap == null) { drawImage(picture, alpha = fade.value); return }
        frozen.record {
            drawImage(picture)
            drawCircle(Color.Black, reach(tap, size) * (1f - fade.value), tap, blendMode = BlendMode.Clear)
        }
        drawLayer(frozen)
    }
    Box(
        Modifier.fillMaxSize().drawWithContent {
            if (recording) {
                layer.record { this@drawWithContent.drawContent(); last() }
                drawLayer(layer)
            } else { drawContent(); last() }
        },
    ) { content() }
}

@Composable
fun KavTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme(),
        typography = Typography(
            titleLarge = K.type.largeTitle,
            titleMedium = K.type.title,
            titleSmall = K.type.headline,
            labelLarge = K.type.bodyStrong,
            labelMedium = K.type.caption,
            // For text that sets no style of its own.
            bodyLarge = TextStyle(fontFamily = K.font, fontSize = 14.sp, color = K.text),
            bodyMedium = TextStyle(fontFamily = K.font, fontSize = 13.sp, color = K.text),
            bodySmall = TextStyle(fontFamily = K.font, fontSize = 12.sp, color = K.dim),
        ),
        content = { MapInkFollower(); ThemeFade(content) },
    )
}

// Kav's own type, Open Sans (SIL Open Font License, its copyright and license in the file), with its own Hebrew letters:
// one variable file, drawn at each weight Kav uses. Text is drawn in it unless the rider, a theme or a font pack sets another.
// The file has to be told the weight too: without variationSettings every weight is drawn as its lightest.
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val OpenSans: androidx.compose.ui.text.font.FontFamily = androidx.compose.ui.text.font.FontFamily(
    listOf(400, 500, 600, 700).map {
        androidx.compose.ui.text.font.Font(uk.noammm.kav.R.font.open_sans, FontWeight(it),
            variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(it)))
    },
)

// In font f, or as it is with none.
internal fun TextStyle.inFont(f: androidx.compose.ui.text.font.FontFamily?): TextStyle = if (f == null) this else copy(fontFamily = f)

// The phone's own font: the one Android's text style for the phone's apps names, which is where a phone's maker, and a
// font picked in a ROM's settings, put theirs. The default font is often plain Roboto even then; it's drawn where that
// style names none, only the default itself, or one the phone doesn't have (Compose falls back to it).
fun phoneFont(ctx: android.content.Context): androidx.compose.ui.text.font.FontFamily {
    val style = ctx.obtainStyledAttributes(android.R.style.TextAppearance_DeviceDefault, intArrayOf(android.R.attr.fontFamily))
    val name = style.getString(0)
    style.recycle()
    if (name.isNullOrEmpty() || name == "sans-serif") return androidx.compose.ui.text.font.FontFamily.Default
    return androidx.compose.ui.text.font.FontFamily(listOf(400, 500, 600, 700).map {
        androidx.compose.ui.text.font.Font(androidx.compose.ui.text.font.DeviceFontFamilyName(name), androidx.compose.ui.text.font.FontWeight(it))
    })
}
