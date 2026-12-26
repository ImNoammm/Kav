package uk.noammm.kav.pay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import uk.noammm.kav.data.PayCalls
import uk.noammm.kav.data.PayTarget
import uk.noammm.kav.data.Ticket
import uk.noammm.kav.data.TicketScreens
import uk.noammm.kav.data.Tickets

// Kav payments' side of PayBridge: each thing it needs from Kav, asked of Kav's provider. Kav keeps the tickets and the
// rider's choices; nothing of them is kept here. Before every call the app behind Kav's provider must be signed with this
// app's own key (kav): another app under Kav's name gets nothing and the reader turns itself off. Kav proven, what it says
// is trusted; the payment app's package and signer still come from this app's own PayTarget, Kav only says which one.
internal object Bridge {
    class State(
        val on: Boolean, val app: PayTarget.App, val payTapped: Long, val armedAt: Long, val button: Boolean, val split: Boolean,
        val showAsked: Long, val placeOpenedAt: Long, val fareAsked: Boolean,
    )

    private val OFF = State(false, PayTarget.RAV_PASS, 0, 0, false, false, 0, 0, false)

    // Kav's last answer, used for this long: the reader looks a few times a second while the payment app changes.
    private const val FRESH_MS = 200L
    @Volatile private var last = OFF
    @Volatile private var lastAt = -FRESH_MS

    init { PayTarget.current = { last.app } }

    private val authority = PayCalls.authority(BuildConfig.KAV_PACKAGE)
    private val uri: Uri by lazy { Uri.parse("content://$authority") }

    // Who answers at Kav's provider, as the phone says: the app it belongs to, and whether that app is signed as this one.
    enum class Answerer { KAV, NONE, STRANGER }

    fun answerer(providerPackage: String?, sameSigner: Boolean): Answerer = when {
        providerPackage == null -> Answerer.NONE
        providerPackage == BuildConfig.KAV_PACKAGE && sameSigner -> Answerer.KAV
        else -> Answerer.STRANGER
    }

    private fun kav(ctx: Context): Answerer {
        val pm = ctx.packageManager
        val owner = runCatching { pm.resolveContentProvider(authority, 0)?.packageName }.getOrNull()
        return answerer(owner, owner != null && runCatching { pm.checkSignatures(ctx.packageName, owner) }.getOrNull() == PackageManager.SIGNATURE_MATCH)
    }

    // Asked of Kav alone. No provider for a moment (Kav being updated) is no answer; a stranger turns the reader off.
    fun call(ctx: Context, method: String, extras: Bundle? = null): Bundle? = when (kav(ctx)) {
        // Unstable: with the usual kind Android ends this app along with a Kav that's ended as it answers (updated, or out
        // of memory), and keeps the reader off after that.
        Answerer.KAV -> runCatching { ctx.contentResolver.acquireUnstableContentProviderClient(uri)?.use { it.call(method, null, extras) } }.getOrNull()
        Answerer.NONE -> null
        Answerer.STRANGER -> { (ctx as? AccessibilityService)?.disableSelf(); null }
    }

    fun state(ctx: Context): State {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAt < FRESH_MS) return last
        val b = call(ctx, PayCalls.STATE)
        last = if (b == null) OFF else State(
            on = b.getBoolean(PayCalls.K_ON),
            app = app(b.getString(PayCalls.K_PAY_PKG)),
            payTapped = b.getLong(PayCalls.K_PAY_TAPPED), armedAt = b.getLong(PayCalls.K_ARMED),
            button = b.getBoolean(PayCalls.K_BUTTON), split = b.getBoolean(PayCalls.K_SPLIT),
            showAsked = b.getLong(PayCalls.K_SHOW_ASKED), placeOpenedAt = b.getLong(PayCalls.K_PLACE),
            fareAsked = b.getBoolean(PayCalls.K_FARE_ASKED),
        )
        lastAt = now
        return last
    }

    // The payment app Kav says the rider chose, as this app knows it: Rav-Pass unless it's egg.
    fun app(pkg: String?): PayTarget.App = if (pkg == PayTarget.EGG.pkg) PayTarget.EGG else PayTarget.RAV_PASS

    // Asked again at the next look (after something here changed Kav's state).
    fun stale() { lastAt = -FRESH_MS }

    fun on(ctx: Context) = state(ctx).on

    // Kav no longer on the phone, or an app under its name not signed as this one: nothing to read tickets for. Asked by
    // name, not of the provider, so a Kav being updated still counts as Kav.
    fun kavGone(ctx: Context) =
        runCatching { ctx.packageManager.checkSignatures(ctx.packageName, BuildConfig.KAV_PACKAGE) }.getOrNull() != PackageManager.SIGNATURE_MATCH

    // A ticket read, kept by Kav: its stored form and whether it's new. Null when Kav kept nothing.
    fun add(ctx: Context, t: Ticket): Pair<Ticket, Boolean>? {
        val b = call(ctx, PayCalls.ADD, Bundle().apply { putString(PayCalls.K_TICKETS, Tickets.text(listOf(t))) }) ?: return null
        val stored = Tickets.list(b.getString(PayCalls.K_TICKETS)).firstOrNull() ?: return null
        return stored to b.getBoolean(PayCalls.K_NEW)
    }

    fun end(ctx: Context, kinds: Set<TicketScreens.Kind>, since: Long) {
        call(ctx, PayCalls.END, Bundle().apply { putStringArray(PayCalls.K_KINDS, kinds.map { it.name }.toTypedArray()); putLong(PayCalls.K_SINCE, since) })
    }

    fun returnedBefore(ctx: Context, key: String): Boolean =
        call(ctx, PayCalls.RETURNED, Bundle().apply { putString(PayCalls.K_KEY, key) })?.getBoolean(PayCalls.K_RESULT) ?: true

    fun markReturned(ctx: Context, key: String) {
        call(ctx, PayCalls.RETURNED, Bundle().apply { putString(PayCalls.K_KEY, key); putBoolean(PayCalls.K_MARK, true) })
    }

    fun fare(ctx: Context, text: String) { call(ctx, PayCalls.FARE, Bundle().apply { putString(PayCalls.K_TEXT, text) }); stale() }

    fun placeDone(ctx: Context) { call(ctx, PayCalls.PLACE_DONE); stale() }

    fun pill(ctx: Context): Bundle? = call(ctx, PayCalls.PILL)
}
