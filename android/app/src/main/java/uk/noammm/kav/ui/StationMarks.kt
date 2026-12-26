package uk.noammm.kav.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.metronitStops
import kotlin.math.roundToInt

// Train and light rail stations, the Carmelit's, the Rakavlit's and the Metronit's stops stand out among a map's stops:
// each in a square plate of its line's color with its mode's mark, where any other stop is a plain ring. Square, as the
// round ones are the vehicles'.

// What kind of a station it is, and its color.
internal class StationLook(val mode: Mode, val plate: ModePlate)

internal fun isStationMarkerType(routeType: Int): Boolean = routeType >= 0 && when (modeOf(routeType)) {
    Mode.TRAIN, Mode.TRAM, Mode.SUBWAY, Mode.FUNICULAR, Mode.CABLE, Mode.GONDOLA -> true
    else -> false
}

// Null for a plain stop.
internal fun stationLook(net: Net, stop: Int): StationLook? {
    val type = net.stopType.getOrElse(stop) { -1 }
    if (isStationMarkerType(type)) return StationLook(modeOf(type), plateFor(type) ?: plainPlate())
    if (stop !in net.metronitStops()) return null
    return StationLook(Mode.BUS, operatorPlate(Operators.ofGtfs(uk.noammm.kav.data.SUPERBUS), MapInk.iconsLight) ?: plainPlate())
}

private fun plainPlate() = MapInk.icons.let { ModePlate(it.textSecondary, it.textSecondary, it.bg) }

// A map's stops as they are marked: a ring, or a station's own mark. They fade as one (TileMap's outStops).
internal fun stopMarks(net: Net, stops: List<Int>, density: Float): MapGeometry {
    val dots = ArrayList<MapDot>(stops.size * 2)
    val markers = ArrayList<MapMarker>()
    val images = HashMap<String, ImageBitmap>()
    for (i in stops) {
        val look = stationLook(net, i)
        if (look != null) {
            val (name, image) = stationMark(look, density)
            images[name] = image
            markers += MapMarker(net.lat[i], net.lon[i], name)
        } else {
            dots += MapDot(net.lat[i], net.lon[i], MapInk.bg, 6f, fade = FADE_STOPS)
            dots += MapDot(net.lat[i], net.lon[i], Color.Transparent, 4.2f, MapInk.muted, 1.6f, fade = FADE_STOPS)
        }
    }
    return MapGeometry(dots = dots, markers = markers, images = images)
}

private const val STATION_R = 8.75f
private const val STATION_EDGE = 1.25f
private const val PICKED_R = 14f

private val drawnStations = HashMap<String, ImageBitmap>()

// The mark and its image's name. picked: inside the accent ring, on the map's ground, as a stop picked on a map is.
internal fun stationMark(look: StationLook, density: Float, picked: Boolean = false): Pair<String, ImageBitmap> {
    val ground = MapInk.icons.bg
    val accent = if (picked) MapInk.iconAccent else Color.Transparent
    val name = "kav-station-${look.mode.name}-${look.plate.fill.toArgb()}-${ground.toArgb()}-${accent.toArgb()}-${(density * 10).roundToInt()}"
    return name to drawnStations.getOrPut(name) {
        val r = STATION_R * density
        val outer = r + STATION_EDGE * density
        val whole = if (picked) (PICKED_R + 2f) * density else outer
        val out = android.graphics.Bitmap.createBitmap((whole * 2f).toInt() + 2, (whole * 2f).toInt() + 2, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val mid = out.width / 2f
        fun square(half: Float, corner: Float) = canvas.drawRoundRect(mid - half, mid - half, mid + half, mid + half, corner, corner, paint)
        paint.color = ground.toArgb()
        if (picked) {
            canvas.drawCircle(mid, mid, whole, paint)
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = 2.4f * density
            paint.color = accent.toArgb()
            canvas.drawCircle(mid, mid, PICKED_R * density, paint)
            paint.style = android.graphics.Paint.Style.FILL
        } else square(outer, 6f * density)
        paint.color = look.plate.fill.toArgb()
        square(r, 5f * density)
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = 0.8f * density
        paint.color = look.plate.edge.toArgb()
        square(r - 0.4f * density, 4.6f * density)
        val glyph = modeMark(look.mode, (12f * density).roundToInt().coerceAtLeast(8), look.plate.ink).asAndroidBitmap()
        canvas.drawBitmap(glyph, mid - glyph.width / 2f, mid - glyph.height / 2f, null)
        out.asImageBitmap()
    }
}
