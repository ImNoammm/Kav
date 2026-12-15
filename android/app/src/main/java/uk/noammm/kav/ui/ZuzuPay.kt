package uk.noammm.kav.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uk.noammm.kav.Prefs

// Not a PayApp: that enum is only for providers backed by HopOn's links and ticket reader.
internal object ZuzuPay {
    private const val WEBSITE = "https://zuzu.prat.idf.il/"
    var selected by mutableStateOf(false)
        private set

    fun refresh(ctx: Context) { selected = Prefs.payWithZuzu(ctx) }
    fun label() = T("Zuzu", "זוזו")
    fun openLabel() = T("Open Zuzu", "פתיחת זוזו")

    // Let Android give the official link to its chosen non-browser handler (including a WebAPK).
    // Shortcuts that do not register as a link handler cannot be launched by another app.
    fun open(ctx: Context) {
        fun openWebsite(preferredHandler: Boolean): Boolean = try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(WEBSITE)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (preferredHandler && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER or Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT)
                }
            }
            ctx.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        val opened = openZuzuLink(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
            preferred = { openWebsite(true) }, fallback = { openWebsite(false) })
        if (!opened) Toast.makeText(ctx, T("Couldn't open the Zuzu link.", "לא ניתן לפתוח את הקישור לזוזו."),
            Toast.LENGTH_LONG).show()
    }
}

// Do not fall through to Rav-Pass, egg or a payment extension from a Zuzu tap.
internal inline fun routePayTap(useZuzu: Boolean, zuzu: () -> Unit, standard: () -> Unit) {
    if (useZuzu) zuzu() else standard()
}

// On older Android versions one ordinary web intent is all the system supports.
internal inline fun openZuzuLink(tryPreferred: Boolean, preferred: () -> Boolean, fallback: () -> Boolean): Boolean =
    (tryPreferred && preferred()) || fallback()
