package uk.noammm.kav.pay

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import uk.noammm.kav.data.PayCalls
import uk.noammm.kav.data.Ticket
import uk.noammm.kav.data.TicketCode
import uk.noammm.kav.data.TicketScreens
import uk.noammm.kav.data.Tickets
import java.util.concurrent.Executors

// Kav payments' ticket reader: an accessibility service Android lets watch Rav-Pass alone (res/xml/ticket_reader.xml), turned
// on by the rider after Kav's own sheet says what it does (Kav's PaySetup). What it reads goes to Kav alone, through Kav's
// PayBridge (Bridge), and Kav keeps it; nothing is kept here. Right after a purchase it saw, it taps Rav-Pass's
// inspection drawer open once to read the code (an accessibility click on that bar alone, Noam's yes of 19 Nov); it never
// taps anything else, types, scrolls or gestures in Rav-Pass. On a screen that isn't one of Rav-Pass's ticket screens (TicketScreens, by view ids) it reads no
// text, keeps nothing and takes no picture. On a ticket screen it reads the cards' texts and takes a picture (of Rav-Pass's
// window alone from Android 14), crops it to each code, decodes the code on the phone and lets the picture go at once:
// Kav keeps what the code says, never an image of Rav-Pass's screen. The same service draws the button back to Kav over
// Rav-Pass (BackButton).
class TicketReader : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private var busySince = 0L

    // Kav turning paying off (PayCalls.ACTION_OFF, only Kav can send it), or Kav removed: the reader turns itself off.
    private val off = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent?) {
            if (intent?.action == PayCalls.ACTION_OFF || Bridge.kavGone(ctx)) disableSelf()
        }
    }

    override fun onServiceConnected() {
        before = null
        if (Bridge.kavGone(this)) { disableSelf(); return }
        ContextCompat.registerReceiver(this, off, IntentFilter(PayCalls.ACTION_OFF), PayCalls.permission(BuildConfig.KAV_PACKAGE), null,
            ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(this, off, IntentFilter(Intent.ACTION_PACKAGE_FULLY_REMOVED).apply { addDataScheme("package") },
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(off) }
        BackButton.disarm()
        main.removeCallbacksAndMessages(null); work.shutdown(); super.onDestroy()
    }

    override fun onInterrupt() {}

    // Rav-Pass's screen changing: looked at 200 ms after its last change, and at the latest half a second after the first
    // while it keeps changing (its success animation), so neither a settling screen nor a moving one keeps it waiting.
    private var pendingSince = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // An event from the payment app that isn't the one chosen in Kav (asked each time, Bridge.state) is ignored, as every
        // other app's is.
        if (event?.packageName != Bridge.state(this).app.pkg || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        // The payment app coming up after a Pay tap in Kav: the button back to Kav.
        BackButton.watch(this)
        if (!Bridge.on(this)) return
        val now = System.currentTimeMillis()
        if (pendingSince == 0L) pendingSince = now
        main.removeCallbacks(look)
        main.postDelayed(look, minOf(200L, (pendingSince + 500 - now).coerceAtLeast(0)))
    }

    private fun lookAgain(ms: Long) { main.removeCallbacks(look); main.postDelayed(look, ms) }

    private val look = Runnable {
        pendingSince = 0L
        // A picture that never came back doesn't leave the reader stuck.
        val busy = busySince != 0L && System.currentTimeMillis() - busySince < 5_000
        if (!busy && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { lookNow() }.onFailure { busySince = 0L }
    }

    // Timing only (step names and milliseconds since the Pay tap, never anything read), in a build made with
    // -PkavTicketTiming=true; release builds have it off.
    private fun timing(step: String) {
        if (BuildConfig.TICKET_TIMING) android.util.Log.d("KavTicketTiming", "$step +${System.currentTimeMillis() - Bridge.state(this).payTapped} ms")
    }

    // Only the chosen app, signed by its own certificate, is read (a debug build reads Kav's test stand-in too).
    @RequiresApi(Build.VERSION_CODES.R)
    private fun genuine(): Boolean = BuildConfig.DEBUG || runCatching {
        packageManager.hasSigningCertificate(TicketScreens.PACKAGE, TicketScreens.SIGNER.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
            PackageManager.CERT_INPUT_SHA256)
    }.getOrDefault(false)

    // The code areas last seen, since when, and how many pictures they've had: a code is read once it has held still and
    // whole for a moment (not a drawer still sliding open), and tried again a few times if it doesn't decode.
    private var codeAreas: List<List<Int>>? = null
    private var codeAreasSince = 0L
    private var tries = 0
    private var cutLooks = 0
    private var readAreas: List<List<Int>>? = null

    @RequiresApi(Build.VERSION_CODES.R)
    private fun lookNow() {
        val root = rootInActiveWindow
        if (root == null || root.packageName != TicketScreens.PACKAGE || !genuine() || !Bridge.on(this)) { noTicketSince = 0L; return }
        val viewed = Viewed(root)
        timing("look")
        // 1. A purchase: Rav-Pass's Done screen seen to appear after another of its screens. No code needed for it.
        // Only looks with Rav-Pass's window focused count: while another app is starting over it, its window can still be
        // the active one in a state between screens (seen on the emulator: a Done screen then "appeared" twice).
        val front = inFront(root)
        // 0. Sent by "Get it from Rav-Pass" (FareFromRavPass): its Profile tab's profile name, and nothing else of it.
        if (front && Bridge.state(this).fareAsked) readFare(viewed)
        val seen = if (front) TicketScreens.seen(viewed) else TicketScreens.Seen.NONE
        if (front) backFromPlace(viewed)
        // Not right after the drawer's list was open: its "Show ticket" reopens the Done screen of a ticket already bought
        // (Rav-Pass has two ways into its Done screen: that button, and the approve screen of a real purchase). The Done
        // screen straight after the open list is never a purchase (before is INSPECT); the wait covers a look in between
        // that caught Rav-Pass mid-change. It is short on purpose: a real purchase can't be scanned with the list open
        // over the camera, and closing it, scanning, approving and Rav-Pass's own answer take longer than this.
        // From 10.2.39 a ride just paid opens the drawer by itself on its ticket instead (opened). The ticket it was last open
        // on, seen again after a message over it, isn't another.
        val at = System.currentTimeMillis()
        val opened = if (seen == TicketScreens.Seen.INSPECT) TicketScreens.opened(viewed, at) else null
        // Straight after an Approve screen it is: a friend's ride on the same bus, paid in the same minute. The scan screen
        // is up for a moment in between; for longer, the rider canceled and opened the drawer.
        val approved = rideAt > inspectedAt && (before == TicketScreens.Seen.OTHER || before == TicketScreens.Seen.BAR && at - barAt < BAR_MS)
        val again = opened != null && !approved && (opened == inspected && at - inspectedAt < TicketScreens.JUST_MS ||
            before != TicketScreens.Seen.OTHER && TicketScreens.sameRide(opened, bought, boughtAt))
        val witnessed = TicketScreens.witnessed(before, seen, told = opened?.time != null) && at - inspectedAt > INSPECT_MS && !again
        // The drawer open with its ticket still coming up: looked at again before it counts as seen.
        val coming = seen == TicketScreens.Seen.INSPECT && TicketScreens.filling(viewed)
        if (seen == TicketScreens.Seen.BAR && before != seen) barAt = at
        if (seen != TicketScreens.Seen.NONE && !coming) before = seen
        if (seen == TicketScreens.Seen.INSPECT && !coming) { inspectedAt = at; inspected = opened ?: inspected }
        // The fare's reach, its price and the ride on the Approve screen, held in memory for the purchase that follows it.
        if (front) TicketScreens.band(viewed)?.let { band = it; bandAt = at }
        if (front) TicketScreens.price(viewed)?.let { price = it; priceAt = at }
        if (front) TicketScreens.approving(viewed)?.let { ride = it; rideAt = at }
        if (witnessed) (TicketScreens.done(viewed) ?: opened?.let { TicketScreens.paid(it, ride?.takeIf { at - rideAt < BAND_MS }) })?.let { seenDone(it) }
        // Rav-Pass's "No active ticket" bar, up and in front for NO_TICKET_MS: the tickets of that family end.
        val gone = if (front) TicketScreens.noTicket(viewed) else null
        val now0 = System.currentTimeMillis()
        if (gone == null) noTicketSince = 0L
        else if (noTicketSince == 0L) { noTicketSince = now0; lookAgain(NO_TICKET_MS) }
        else if (now0 - noTicketSince < NO_TICKET_MS) lookAgain(NO_TICKET_MS - (now0 - noTicketSince))
        else Bridge.end(this, gone, noTicketSince)
        // Sent here by a ticket's "Open in Rav-Pass": its inspection drawer opened for the rider, once (Noam, 19 Nov).
        val asked = Bridge.state(this).showAsked
        if (front && asked > 0 && System.currentTimeMillis() - asked < SHOW_MS && TicketScreens.handle(viewed) != null) tapDrawer("show:$asked")
        // 2. A code: the inspection drawer's list open with a code on screen, on the Done screen or the scan screen.
        // While a purchase waits for its code after the reader's tap, it keeps looking on its own (Rav-Pass's events
        // alone left gaps of over a second on the emulator).
        if (waiting != null) lookAgain(STILL_MS)
        val screen = TicketScreens.read(viewed) ?: run { codeAreas = null; readAreas = null; return }
        val areas = screen.cards.map { it.code!!.toList() }
        if (areas == readAreas) return
        val now = System.currentTimeMillis()
        if (areas != codeAreas) {
            codeAreas = areas; codeAreasSince = now; tries = 0; cutLooks = 0; timing("code-on-screen")
            // The wait for a purchase's code counts from when the code shows, however slowly Rav-Pass's drawer opened.
            if (waiting != null) { main.removeCallbacks(deadline); main.postDelayed(deadline, CODE_WAIT_MS) }
            lookAgain(STILL_MS); return
        }
        // Whole: a code is square; one cut by the screen's edge or a half-open drawer isn't.
        // A few looks more, then only Rav-Pass's own next change: a code that stays cut (scrolled half out of sight)
        // isn't looked at three times a second for as long as it's there.
        if (screen.cards.any { c -> val b = c.code!!; kotlin.math.abs((b[2] - b[0]) - (b[3] - b[1])) > 4 }) { if (++cutLooks < 10) lookAgain(STILL_MS); return }
        cutLooks = 0
        if (now - codeAreasSince < STILL_MS) { lookAgain(STILL_MS - (now - codeAreasSince)); return }
        // Ten pictures that didn't decode: no more of this code until it changes.
        if (tries >= 10) return
        // Rav-Pass's own window in front, not under the shade or anything else: else no picture.
        if (!inFront(root)) { timing("not-in-front"); lookAgain(500); return }
        busySince = now
        timing("picture-asked")
        picture(root, screen) { codes ->
            busySince = 0L
            timing("picture-decoded ${codes.count { it != null }}/${codes.size}")
            runCatching {
                if (!Bridge.on(this)) return@runCatching
                val read = Ticket.from(screen, codes, System.currentTimeMillis())
                if (read == null) { if (++tries < 10) lookAgain(500); return@runCatching }
                readAreas = areas
                val (stored, new) = Bridge.add(this, read) ?: return@runCatching
                timing(if (new) "code-kept-new" else "code-kept-with-its-ticket")
                // A group with passengers' codes still to read: Rav-Pass's list of cards moved on to the next one by itself
                // (the accessibility scroll action, no gesture), until every code is read or no card more can be reached.
                if (!stored.complete && pages < stored.expected - 1 && scrollCards(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                    pages++; timing("scrolled-to-card ${pages + 1}")
                    codeAreas = null; readAreas = null
                    if (stored.key == waiting) { main.removeCallbacks(deadline); main.postDelayed(deadline, CODE_WAIT_MS) }
                    lookAgain(STILL_MS)
                    return@runCatching
                }
                scrollBack()
                // The purchase waiting for its code before the rider is brought back: now, code and all.
                if (stored.key == waiting) {
                    waiting = null; main.removeCallbacks(deadline)
                    BackButton.reading = BackButton.Reading.GOT
                    // Rav-Pass was in front when the code came up: the second look counts from then.
                    returnIfStillThere(stored.key, wait = CONFIRM_MS - (System.currentTimeMillis() - codeAreasSince))
                } else if (stored.key == gate) {
                    // A gate ticket stays in Rav-Pass, where it's scanned: the button says Kav has it, then goes back to its words.
                    gate = null
                    BackButton.reading = BackButton.Reading.GOT
                    main.postDelayed(settled, GOT_MS)
                }
            }
        }
    }

    // Only within a while of "Get it from Rav-Pass" in Kav (Kav's FareFromRavPass.WAIT_MS), only on Rav-Pass's Profile tab (its profile type and
    // that row's title both there): the text of its profile type alone. Rav-Pass fills it in once its server answers, so
    // an empty one is looked at again for a few seconds before it counts as no profile. Then the rider is brought back.
    private var fareEmptySince = 0L

    private fun readFare(viewed: Viewed) {
        if (find(viewed, TicketScreens.PROFILE_TYPE_TITLE) == null) return
        val type = find(viewed, TicketScreens.PROFILE_TYPE) ?: return
        val text = type.text?.trim().orEmpty()
        val now = System.currentTimeMillis()
        if (text.isEmpty()) {
            if (fareEmptySince == 0L) fareEmptySince = now
            if (now - fareEmptySince < FARE_EMPTY_MS) { lookAgain(500); return }
        }
        fareEmptySince = 0L
        // Kav matches it against Rav-Pass's own list of profiles and keeps it.
        Bridge.fare(this, text)
        back(this, null)
    }

    // A view by its id, by ids alone: no text is asked for on the way.
    private fun find(n: TicketScreens.Node, id: String): TicketScreens.Node? =
        if (n.id == id) n else n.children.firstNotNullOfOrNull { find(it, id) }

    // The last kind of Rav-Pass screen looked at; null until the first look (a Done screen already up isn't witnessed).
    private var before: TicketScreens.Seen? = null
    private var inspectedAt = 0L
    private var barAt = 0L
    // The last ride seen bought.
    private var bought: TicketScreens.Done? = null
    private var boughtAt = 0L
    private var inspected: TicketScreens.Opened? = null
    private var band: Int? = null
    private var bandAt = 0L
    private var price: Int? = null
    private var priceAt = 0L
    private var ride: TicketScreens.Done? = null
    private var rideAt = 0L
    private var noTicketSince = 0L

    // Rav-Pass's Done screen seen to appear: the purchase Kav saw. Then the reader taps its inspection drawer open (once,
    // that bar alone) so the code is read; for a bus, after a hand-off from Kav, the rider comes back once the code is
    // kept, or after CODE_WAIT_MS without it (the ticket then says its code is in Rav-Pass).
    private var waiting: String? = null
    private var deadline = Runnable {}
    // A train or light rail ticket just bought, its code still to be read.
    private var gate: String? = null
    private val settled = Runnable { gate = null; if (waiting == null) BackButton.reading = BackButton.Reading.NO }

    private fun seenDone(d: TicketScreens.Done) {
        val now = System.currentTimeMillis()
        bought = d; boughtAt = now
        timing("done-seen")
        val reach = band.takeIf { now - bandAt < BAND_MS }
        val quoted = price.takeIf { now - priceAt < BAND_MS }
        band = null; price = null; ride = null; pages = 0; gate = null
        main.removeCallbacks(settled)
        // The drawer tapped open first, before the purchase is kept (saving it brings Kav's shortcuts and notification up
        // to date, which took the main thread 0.4 s on the emulator): its code is what the rider waits for.
        val ticket = Ticket.purchase(d, now, reach, quoted)
        if (Bridge.on(this) && ticket.overAt > now) runCatching { tapDrawer(ticket.key) }
        val (stored, new) = Bridge.add(this, ticket) ?: return
        if (!new) return
        if (!Tickets.handedOff(now, Bridge.state(this).payTapped)) return
        if (!Tickets.returns(stored, new)) {
            gate = stored.key
            BackButton.reading = BackButton.Reading.READING
            main.postDelayed(settled, 2 * CODE_WAIT_MS)
        } else {
            waiting = stored.key
            // The button over Rav-Pass says Kav has it, until the code is kept (BackButton.reading).
            BackButton.reading = BackButton.Reading.READING
            main.removeCallbacks(deadline)
            deadline = Runnable {
                if (waiting != stored.key) return@Runnable
                // A picture already on its way is waited for (a little): the code is that close.
                if (busySince != 0L && System.currentTimeMillis() - busySince < PICTURE_WAIT_MS) { main.postDelayed(deadline, 200); return@Runnable }
                waiting = null; timing("code-wait-over"); BackButton.reading = BackButton.Reading.NO; scrollBack()
                runCatching { returnIfStillThere(stored.key) }
            }
            // Counted again from the tap itself once it's made (tapDrawer).
            main.postDelayed(deadline, CODE_WAIT_MS)
        }
    }

    // The places of Rav-Pass's no-go views on the screen in front (TicketScreens.NO_GO): their bounds only, no text.
    fun noGo(): List<IntArray> {
        val root = rootInActiveWindow ?: return emptyList()
        if (root.packageName != TicketScreens.PACKAGE) return emptyList()
        return TicketScreens.NO_GO.flatMap { id ->
            root.findAccessibilityNodeInfosByViewId("${TicketScreens.PACKAGE}:id/$id").filter { it.isVisibleToUser }
                .map { n -> Rect().also { n.getBoundsInScreen(it) }.let { intArrayOf(it.left, it.top, it.right, it.bottom) } }
        }
    }

    // One Back from a Rav-Pass place Kav opened goes back to Kav. Discount profile, Passengers, Coupons, Support and
    // Payment cards open over Rav-Pass's Profile tab (10.2.30's C1571d0 navigates there first), so Back would first show that
    // tab and need a second press: once the screen Kav opened has been seen, the Profile tab coming up after it (Back, or
    // Rav-Pass's own close) brings Kav to the front instead. Home never shows the tab, so it's never mistaken for Back.
    private var sawPlace = false

    private fun backFromPlace(viewed: Viewed) {
        val at = Bridge.state(this).placeOpenedAt
        if (at == 0L || System.currentTimeMillis() - at > PLACE_MS) { sawPlace = false; return }
        val tab = TicketScreens.profileTab(viewed)
        if (!tab) { sawPlace = true; return }
        if (!sawPlace) return
        Bridge.placeDone(this); sawPlace = false
        timing("back-from-place")
        back(this, null)
    }

    // How many cards of a group the reader has moved Rav-Pass's list on by, to put it back as it was (scrollBack).
    private var pages = 0

    private fun scrollCards(action: Int): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName != TicketScreens.PACKAGE || !inFront(root)) return false
        val list = TicketScreens.LISTS.asSequence()
            .flatMap { root.findAccessibilityNodeInfosByViewId("${TicketScreens.PACKAGE}:id/$it").asSequence() }
            .firstOrNull { it.isScrollable } ?: return false
        return list.performAction(action)
    }

    // Back to the group's first card, once its codes are read or no more can be.
    private fun scrollBack() {
        while (pages > 0 && scrollCards(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) pages--
        pages = 0
    }

    // The one tap the reader makes: the drawer's bar, an accessibility click (no gesture), once per purchase, only with
    // Rav-Pass's window focused and its drawer still closed. If the bar itself takes no click, the drawer's own handle.
    private var tappedFor: String? = null

    private fun tapDrawer(key: String) {
        if (tappedFor == key) return
        val root = rootInActiveWindow ?: return
        if (root.packageName != TicketScreens.PACKAGE || !inFront(root) || !Bridge.on(this)) return
        val bar = (TicketScreens.handle(Viewed(root)) as? Viewed)?.n ?: run { timing("tap-no-drawer"); return }
        tappedFor = key
        val target = if (bar.isClickable) bar else bar.findAccessibilityNodeInfosByViewId("${TicketScreens.PACKAGE}:id/card_validity_open_close")
            .firstOrNull { it.isClickable } ?: (0 until bar.childCount).mapNotNull { bar.getChild(it) }.firstOrNull { it.isClickable }
        val tapped = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        timing(if (tapped) "tapped-drawer" else "tap-refused")
        if (tapped) {
            if (waiting == key) { main.removeCallbacks(deadline); main.postDelayed(deadline, CODE_WAIT_MS) }
            lookAgain(400)
        }
    }

    // Only if Rav-Pass is still what is in front, on its Done or ticket screen: never over another screen or app.
    // Looked at twice, CONFIRM_MS apart: an app the rider opened a moment before can still be starting, with Rav-Pass
    // in front until it has drawn; the second look sees it then. (An app slower than that still isn't caught.)
    private fun returnIfStillThere(key: String, confirmed: Boolean = false, wait: Long = CONFIRM_MS) {
        val root = rootInActiveWindow ?: return
        if (root.packageName != TicketScreens.PACKAGE || !inFront(root)) { timing("no-return-not-in-front"); return }
        val viewed = Viewed(root)
        if (TicketScreens.done(viewed) == null && TicketScreens.read(viewed) == null) return
        if (!Bridge.on(this) || Bridge.returnedBefore(this, key)) return
        if (!confirmed) { main.postDelayed({ runCatching { returnIfStillThere(key, true) } }, wait.coerceAtLeast(0)); return }
        Bridge.markReturned(this, key)
        timing("back-to-kav")
        back(this, key)
    }

    // Whether Rav-Pass's own window has the focus: Android's notification shade, a call's screen or a dialog over it takes
    // the focus while Rav-Pass's window can still be the "active" one. Only Rav-Pass's window is asked; unknown is no.
    private fun inFront(root: AccessibilityNodeInfo?): Boolean =
        runCatching { root?.window.let { Tickets.frontApp(it?.isFocused, it?.type) } }.getOrDefault(false)

    // The picture, each card's code cut out of it and decoded, and the picture let go. From Android 14, of Rav-Pass's window
    // alone; before, of the display, and kept only if Rav-Pass's same ticket screen is still in front when it arrives.
    @RequiresApi(Build.VERSION_CODES.R)
    private fun picture(root: AccessibilityNodeInfo, screen: TicketScreens.Screen, done: (List<Pair<String, String>?>) -> Unit) {
        val none = screen.cards.map { null }
        // Android forgets a picture whose answer comes as this app's memory is being cleaned: asked for again, instead of
        // waited for while the rider is taken back without the code.
        var over = false
        val lost = Runnable { over = true; timing("picture-lost"); done(none) }
        val callback = object : TakeScreenshotCallback {
            override fun onSuccess(shot: ScreenshotResult) {
                main.removeCallbacks(lost)
                timing("picture-got")
                val offset = if (Build.VERSION.SDK_INT >= 34) Rect().also { root.window?.getBoundsInScreen(it) } else Rect()
                val codes = runCatching {
                    val hw = Bitmap.wrapHardwareBuffer(shot.hardwareBuffer, shot.colorSpace)
                    val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle(); shot.hardwareBuffer.close()
                    val read = screen.cards.map { card ->
                        soft?.let { decode(it, card.code!!.let { b -> intArrayOf(b[0] - offset.left, b[1] - offset.top, b[2] - offset.left, b[3] - offset.top) }) }
                    }
                    soft?.recycle()
                    read
                }.getOrElse { runCatching { shot.hardwareBuffer.close() }; none }
                timing("picture-read")
                main.post {
                    // Below Android 14 the picture is of the whole display: only if the same ticket screen is still in front.
                    // Still Rav-Pass's focused window when the picture came (nothing came over it meanwhile); below Android 14,
                    // whose picture is of the whole display, also the same ticket screen.
                    val same = runCatching {
                        val now = rootInActiveWindow
                        now?.packageName == TicketScreens.PACKAGE && inFront(now) && (Build.VERSION.SDK_INT >= 34 ||
                            TicketScreens.read(Viewed(now))?.cards?.map { it.code?.toList() } == screen.cards.map { it.code?.toList() })
                    }.getOrDefault(false)
                    if (!over) done(if (same) codes else none)
                }
            }

            override fun onFailure(errorCode: Int) { main.post { main.removeCallbacks(lost); if (!over) done(none) } }
        }
        main.postDelayed(lost, LOST_MS)
        if (Build.VERSION.SDK_INT >= 34) takeScreenshotOfWindow(root.windowId, work, callback)
        else takeScreenshot(Display.DEFAULT_DISPLAY, work, callback)
    }

    // The window as TicketScreens reads it: ids and bounds for anyone, text only when asked, and only views on screen.
    private class Viewed(val n: AccessibilityNodeInfo) : TicketScreens.Node {
        override val id: String? get() = n.viewIdResourceName
        override val text: String? get() = n.text?.toString()
        override val bounds: IntArray get() = Rect().also { n.getBoundsInScreen(it) }.let { intArrayOf(it.left, it.top, it.right, it.bottom) }
        // A list going down counts its items in rows, one going across (a pager of passengers) in columns.
        override val itemCount: Int? get() = n.collectionInfo?.let { maxOf(it.rowCount, it.columnCount) }?.takeIf { it > 0 }
        override val children: List<TicketScreens.Node> by lazy {
            (0 until n.childCount).mapNotNull { n.getChild(it)?.takeIf { c -> c.isVisibleToUser }?.let(::Viewed) }
        }
    }

    companion object {
        // The second look before Kav comes back (returnIfStillThere).
        const val CONFIRM_MS = 400L
        // How long the button says a gate ticket was read.
        const val GOT_MS = 3_000L
        // The tap a moment after the Done screen is seen; the code given this long to be read before the rider comes back.
        // How long a code's place must hold still before its picture (not a drawer still sliding open).
        const val STILL_MS = 150L
        const val CODE_WAIT_MS = 3_000L
        const val PICTURE_WAIT_MS = 2_000L
        // How long Android's picture may take to come (some 15 ms): after it, it's lost.
        const val LOST_MS = 1_000L
        const val INSPECT_MS = 1_500L
        const val BAR_MS = 1_000L
        // How long the Approve screen's fare reach waits for its Done screen; how long "No active ticket" must stay up.
        const val BAND_MS = 5 * 60_000L
        const val NO_TICKET_MS = 5_000L
        // How long after a ticket's "Open in Rav-Pass" the reader opens the drawer, as Rav-Pass comes up.
        const val SHOW_MS = 15_000L
        // How long Rav-Pass's profile type may stay empty before it counts as no profile.
        const val FARE_EMPTY_MS = 4_000L

        // How long after Kav opened one of Rav-Pass's places that sit over its Profile tab (Kav's RavPass.place) backFromPlace
        // still brings the rider back.
        const val PLACE_MS = 10 * 60_000L

        // A code cut out of the picture (with a margin, as a reader needs its quiet zone), decoded: what it says and its kind.
        internal fun decode(screen: Bitmap, b: IntArray): Pair<String, String>? = runCatching {
            val m = 12
            val l = (b[0] - m).coerceAtLeast(0); val t = (b[1] - m).coerceAtLeast(0)
            val r = (b[2] + m).coerceAtMost(screen.width); val btm = (b[3] + m).coerceAtMost(screen.height)
            val cut = Bitmap.createBitmap(screen, l, t, r - l, btm - t)
            val px = IntArray(cut.width * cut.height).also { cut.getPixels(it, 0, cut.width, 0, 0, cut.width, cut.height) }
            val w = cut.width; val h = cut.height
            cut.recycle()
            TicketCode.decodePixels(px, w, h)
        }.getOrNull()

        // Kav's own screen to the front of its task, opened on the ticket (or as it was left, for none); nothing is pressed
        // in Rav-Pass. Android lets an accessibility service start another app's screen from the background. A Kav that
        // Android ended meanwhile starts with its own launch screen, not an empty page (Android 13 on).
        fun back(ctx: Context, key: String?) {
            BackButton.disarm()
            runCatching {
                ctx.startActivity(Intent().setClassName(BuildConfig.KAV_PACKAGE, "uk.noammm.kav.MainActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .apply { key?.let { putExtra(PayCalls.EXTRA_TICKET, it) } },
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) null
                    else android.app.ActivityOptions.makeBasic().setSplashScreenStyle(android.window.SplashScreen.SPLASH_SCREEN_STYLE_ICON).toBundle())
            }
        }
    }
}
