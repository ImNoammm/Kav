package uk.noammm.kav

import android.app.Activity
import android.content.Context
import android.content.res.Resources
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import uk.noammm.kav.ui.ExtLook
import uk.noammm.kav.ui.Look
import uk.noammm.kav.ui.palette
import kotlin.math.pow

// The launch screen in the rider's look: the page's background, a theme's too, with a dark arrow on a light one and the
// white one on a dark one. While Kav follows the phone with no theme, Android's own launch screen gets it from launch.xml
// (values-night for dark). Anything else can only be told to Android from 13 on (setSplashScreenTheme, kept for the next
// launches), and only as one of the app's own styles: the nearest of launch_tints.xml. Before 13 the launch screen
// follows the phone. The hand-over to Kav (SplashFlight) starts from what Android drew and eases to the page's color.
internal object LaunchLook {
    private fun night(ctx: Context) = Prefs.night(ctx.resources.configuration.uiMode)

    // The launch screen's color as Android drew it, as far as Kav knows before Android hands it over.
    fun bg(ctx: Context): Int {
        val byPhone = palette(Prefs.lookOf(null, night(ctx))).bg.toArgb()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return byPhone
        val kept = Prefs.launchScreen(ctx) ?: return palette(Prefs.look(ctx)).bg.toArgb()
        return if (kept.night != null && kept.night != night(ctx)) byPhone else kept.bg
    }

    // The arrow on a background: Light's text color on a light one, white on a dark one.
    fun ink(bg: Int): Int = if (light(bg)) 0xFF16161A.toInt() else android.graphics.Color.WHITE

    // The launch screen Android was told of. night: the phone's side it is for, null when it is the same on both.
    // of: what it was chosen from, so it is chosen again only when that changes.
    class Kept(val bg: Int, val night: Boolean?, val of: String)

    // As the look, the theme or its colors change, and as Kav starts: Kav may be closed without ever leaving the screen.
    fun follow(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && Prefs.launchScreen(activity)?.of != of(activity)) remember(activity)
    }

    private fun of(ctx: Context) = "${wanted(ctx)} ${Prefs.followsSystem(ctx)} ${night(ctx)} ${BuildConfig.VERSION_CODE}"

    private fun wanted(ctx: Context) = ExtLook.pageColor(Prefs.look(ctx)).toArgb()

    fun remember(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val look = Prefs.look(activity)
        val system = Prefs.followsSystem(activity)
        val wanted = wanted(activity)
        val night = night(activity)
        if (wanted == palette(look).bg.toArgb()) {
            activity.splashScreen.setSplashScreenTheme(
                if (system) Resources.ID_NULL
                else when (look) {
                    Look.LIGHT -> R.style.Theme_Kav_Launch_Light
                    Look.DARK -> R.style.Theme_Kav_Launch_Dark
                    Look.OLED -> R.style.Theme_Kav_Launch_Oled
                }
            )
            Prefs.setLaunchScreen(activity, Kept(wanted, if (system) night else null, of(activity)))
            return
        }
        val tints = activity.resources.getIntArray(R.array.kav_launch_tints)
        val i = nearest(wanted, tints)
        // For System a color is for the phone's side it was chosen on: on the other the launch screen is Kav's own
        // (launch.xml) until Kav has opened there. One that isn't of its side (a light theme for the night too) stays.
        val sided = system && light(tints[i]) != night
        val styles = activity.resources.obtainTypedArray(if (sided) R.array.kav_launch_system else R.array.kav_launch_picked)
        activity.splashScreen.setSplashScreenTheme(styles.getResourceId(i, Resources.ID_NULL))
        styles.recycle()
        Prefs.setLaunchScreen(activity, Kept(tints[i], if (sided) night else null, of(activity)))
    }

    // Which of the tints looks closest to a color: in CIELAB, lightness counting for less, as the eye has it this near
    // black and white.
    fun nearest(color: Int, tints: IntArray): Int {
        val c = lab(color)
        return tints.indices.minBy { i ->
            val t = lab(tints[i])
            (0.7 * (t[0] - c[0])).pow(2) + (t[1] - c[1]).pow(2) + (t[2] - c[2]).pow(2)
        }
    }

    private fun light(color: Int) = lab(color)[0] > 50

    private fun lab(color: Int) = DoubleArray(3).also { ColorUtils.RGBToLAB(color shr 16 and 0xff, color shr 8 and 0xff, color and 0xff, it) }
}
