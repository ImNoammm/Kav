package uk.noammm.kav

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.compose.ui.graphics.toArgb
import uk.noammm.kav.data.PayCalls
import uk.noammm.kav.data.RavPassProfiles
import uk.noammm.kav.data.TicketScreens
import uk.noammm.kav.data.Tickets
import uk.noammm.kav.ui.FareFromRavPass
import uk.noammm.kav.ui.K
import uk.noammm.kav.ui.PayApp
import uk.noammm.kav.ui.PayHandOff
import uk.noammm.kav.ui.PayOverlay
import uk.noammm.kav.ui.T
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Kav's side of what it says with Kav payments (PayCalls): what the reader read comes in here and is kept by Kav, and the
// reader and its button ask here for what Kav knows. It answers Kav payments alone: the app with that name, signed by
// Kav's own key and holding Kav's permission. The signature is checked here, not only through the permission: Android
// can leave that permission's definition with Kav payments, or with nobody, for a while after Kav is removed and put back.
// Every answer but the state is worked out on Kav's main thread, as the reader's own work was when it ran inside Kav.
class PayBridge : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        // Android checks no permission for a provider's call: Kav does, the caller's name and its signer too.
        if (ctx.checkCallingPermission(PayCalls.permission(ctx.packageName)) != PackageManager.PERMISSION_GRANTED ||
            callingPackage != BuildConfig.PAY_PACKAGE ||
            ctx.packageManager.checkSignatures(Binder.getCallingUid(), Process.myUid()) != PackageManager.SIGNATURE_MATCH) return null
        // The reader asks for the state on every event in the payment app, so it's answered at once: it reads only
        // settings and values safe from any thread. The rest waits for Kav's main thread.
        if (method == PayCalls.STATE) return runCatching { answer(method, extras) }.getOrNull()
        var out: Bundle? = null
        val done = CountDownLatch(1)
        main.post { out = runCatching { answer(method, extras) }.getOrNull(); done.countDown() }
        return if (done.await(5, TimeUnit.SECONDS)) out else null
    }

    private fun answer(method: String, extras: Bundle?): Bundle? {
        val ctx = context!!
        return when (method) {
            PayCalls.STATE -> Bundle().apply {
                val app = PayApp.current
                putBoolean(PayCalls.K_ON, TicketStore.on(ctx))
                putString(PayCalls.K_PAY_PKG, app.pkg)
                putLong(PayCalls.K_PAY_TAPPED, Prefs.payTappedAt(ctx))
                putLong(PayCalls.K_ARMED, PayOverlay.armedAt(ctx))
                putBoolean(PayCalls.K_BUTTON, Prefs.payOverlay(ctx))
                putBoolean(PayCalls.K_SPLIT, PayOverlay.split)
                putLong(PayCalls.K_SHOW_ASKED, TicketStore.showAsked)
                putLong(PayCalls.K_PLACE, TicketStore.placeOpenedAt)
                putBoolean(PayCalls.K_FARE_ASKED, FareFromRavPass.asked(ctx))
            }
            PayCalls.ADD -> {
                val read = Tickets.list(extras?.getString(PayCalls.K_TICKETS)).singleOrNull() ?: return null
                val (stored, new) = TicketStore.add(ctx, read) ?: return null
                Bundle().apply { putString(PayCalls.K_TICKETS, Tickets.text(listOf(stored))); putBoolean(PayCalls.K_NEW, new) }
            }
            PayCalls.END -> {
                val kinds = extras?.getStringArray(PayCalls.K_KINDS).orEmpty()
                    .mapNotNull { k -> TicketScreens.Kind.entries.firstOrNull { it.name == k } }.toSet()
                if (kinds.isNotEmpty()) { TicketStore.load(ctx); TicketStore.end(ctx, kinds, extras!!.getLong(PayCalls.K_SINCE)) }
                Bundle()
            }
            PayCalls.RETURNED -> {
                val key = extras?.getString(PayCalls.K_KEY) ?: return null
                TicketStore.load(ctx)
                val before = TicketStore.returnedBefore(key)
                if (extras.getBoolean(PayCalls.K_MARK) && !before) TicketStore.markReturned(ctx, key)
                Bundle().apply { putBoolean(PayCalls.K_RESULT, before) }
            }
            PayCalls.FARE -> {
                if (FareFromRavPass.asked(ctx)) FareFromRavPass.done(ctx, RavPassProfiles.read(extras?.getString(PayCalls.K_TEXT)))
                Bundle()
            }
            PayCalls.PLACE_DONE -> { TicketStore.placeOpenedAt = 0L; Bundle() }
            PayCalls.PILL -> Bundle().apply {
                // Kav started for this alone (Android ended it while the rider was paying): its look and language read now.
                if (!PayOverlay.looked) {
                    T.lang = Prefs.lang(ctx)
                    K.accent = androidx.compose.ui.graphics.Color(Prefs.accent(ctx))
                    K.ownFont = Prefs.font(ctx)
                    K.applyTheme(Prefs.look(ctx))
                }
                putIntArray(PayCalls.K_COLORS, listOf(K.surfaceRaised, K.borderStrong, K.text, K.textSecondary, K.accentInk, K.accent, K.surface4)
                    .map { it.toArgb() }.toIntArray())
                putBoolean(PayCalls.K_RTL, T.rtl)
                putString(PayCalls.K_BACK, T("Back to Kav", "חזרה לKav"))
                putString(PayCalls.K_READING, T("Reading your ticket…", "קוראת את הכרטיס…"))
                putString(PayCalls.K_GOT, T("Got it", "הכרטיס נקרא"))
                putString(PayCalls.K_LINE, tripLine(ctx))
            }
            else -> null
        }
    }

    // The trip's one line, as its notification has it, from what Kav already holds: nothing is asked of anyone.
    // After a Pay tap on a trip's ride, that ride's line and the stop to get off at, for Rav-Pass's approve screen.
    private fun tripLine(ctx: android.content.Context): String? = PayHandOff.shown?.label() ?: runCatching {
        val (journey, step) = TripBridge.journey?.invoke() ?: return null
        tripNotice(journey, step, TripBridge.fixNow?.invoke(), System.currentTimeMillis() / 1000, Prefs.accent(ctx))?.title
    }.getOrNull()?.takeIf { it.isNotBlank() }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    private companion object {
        val main = Handler(Looper.getMainLooper())
    }
}
