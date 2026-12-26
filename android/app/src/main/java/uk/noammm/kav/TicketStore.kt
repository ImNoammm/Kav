package uk.noammm.kav

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uk.noammm.kav.data.PayCalls
import uk.noammm.kav.data.Ride
import uk.noammm.kav.data.RideHistory
import uk.noammm.kav.data.Ticket
import uk.noammm.kav.data.TicketScreens
import uk.noammm.kav.data.Tickets
import java.io.File

// The tickets read by Kav payments' reader (handed to Kav through PayBridge), kept in Kav's no-backup storage only, and
// dropped once over.
internal object TicketStore {
    var kept by mutableStateOf<List<Ticket>>(emptyList())
        private set
    // The ticket Kav was brought back to show (Kav payments' TicketReader.back), until its sheet is closed.
    var opened by mutableStateOf<String?>(null)
    // It's what Kav comes to the front for: on the screen from the first frame, with no page seen before it.
    var inPlace = false
    // When the rider last tapped a ticket's "Open in Rav-Pass": the reader opens Rav-Pass's inspection drawer for them.
    @Volatile var showAsked = 0L
    // When Kav last opened one of Rav-Pass's places that sit over its Profile tab (RavPass.place): one Back from it comes
    // back to Kav (the reader's backFromPlace), until it says it's done with it (PayBridge).
    @Volatile var placeOpenedAt = 0L
    private var loaded = false

    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, "rav-pass-tickets.json")

    // The rides of the tickets kept, for the ride history (RideHistory): kept after their tickets end, until paying is turned
    // off or the rider clears them.
    var history by mutableStateOf<List<Ride>>(emptyList())
        private set
    private fun historyFile(ctx: Context) = File(ctx.noBackupFilesDir, "ride-history.json")

    fun on(ctx: Context): Boolean = Tickets.readerOn(
        Prefs.tickets(ctx),
        android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        BuildConfig.PAY_PACKAGE, PayCalls.READER_CLASS,
    )

    // A ticket read is kept until it ends or the rider turns off "Pay with Rav-Pass" (turnTicketsOff); its ride stays in the
    // history after it ends. The reader switched off
    // by Android (a force stop) or in its accessibility settings only stops new readings (coordinator, 19 Nov 00:20).
    fun load(ctx: Context) {
        if (loaded) return prune(ctx)
        loaded = true
        val text = runCatching { file(ctx).readText() }.getOrNull()
        val read = Tickets.list(text)
        kept = Tickets.current(Tickets.fold(Tickets.live(read, System.currentTimeMillis())))
        history = RideHistory.list(runCatching { historyFile(ctx).readText() }.getOrNull())
        // Once: the copies of one ride that Kav kept before an extension's rides were the same from every source (a bundle
        // file, then its GitHub source) made one.
        val merged = File(ctx.noBackupFilesDir, "ride-history-merged")
        if (!merged.exists()) {
            val once = uk.noammm.kav.ext.KavData.oneEach(history)
            if (once.size == history.size || runCatching { history = once; saveHistory(ctx) }.isSuccess) runCatching { merged.createNewFile() }
        }
        // Tickets kept before there was a history: their rides begin it.
        if (!historyFile(ctx).exists() && kept.isNotEmpty()) { history = kept.fold(history, RideHistory::record); runCatching { saveHistory(ctx) } }
        // A file that doesn't read is left as it is, never replaced by nothing at once.
        if (text == null || read.isNotEmpty() || text.isBlank()) save(ctx)
    }

    fun prune(ctx: Context) {
        val live = Tickets.live(kept, System.currentTimeMillis())
        if (live.size != kept.size) { kept = live; save(ctx) }
    }

    // A ticket read: kept (with "paid at" only for a purchase Kav saw), and whether it's new. Null when nothing was kept.
    fun add(ctx: Context, read: Ticket): Pair<Ticket, Boolean>? {
        load(ctx)
        if (!on(ctx)) return null
        val t = read
        val (all, new) = Tickets.merge(Tickets.live(kept, System.currentTimeMillis()), t)
        kept = all
        runCatching { save(ctx) }
        val stored = all.firstOrNull { it.key == t.key || it.passengers.any { p -> t.passengers.any { q -> q.code == p.code } } } ?: return null
        history = RideHistory.record(history, stored)
        runCatching { saveHistory(ctx) }
        return stored to new
    }

    // A ticket an extension sold (ExtTickets): kept as a read one is, with or without the reader, and its ride in the
    // history. The same key again replaces it, from an extension of the same name from any source too (KavData.family).
    // One already over isn't kept.
    fun put(ctx: Context, t: Ticket) {
        load(ctx)
        val now = System.currentTimeMillis()
        if (t.overAt <= now) return
        val family = uk.noammm.kav.ext.KavData.family(t.key)
        kept = Tickets.current(Tickets.live(kept.filter { uk.noammm.kav.ext.KavData.family(it.key) != family }, now) + t)
        runCatching { save(ctx) }
        history = RideHistory.record(history, t)
        runCatching { saveHistory(ctx) }
    }

    // Rides an extension put in the history (Kav.addRides), each already there by its key brought up to date, and those it
    // took out (removed: their keys).
    fun putRides(ctx: Context, rides: List<Ride>, removed: Set<String> = emptySet()) {
        load(ctx)
        val next = uk.noammm.kav.ext.KavData.withRides(history, rides, removed)
        if (next == history) return
        history = next
        runCatching { saveHistory(ctx) }
    }

    // Rav-Pass says it has no active ticket of these kinds (Kav payments' reader).
    fun end(ctx: Context, kinds: Set<TicketScreens.Kind>, since: Long) {
        val left = Tickets.end(kept, kinds, since)
        if (left.size != kept.size) { kept = left; runCatching { save(ctx) } }
    }

    fun returnedBefore(key: String) = kept.any { it.key == key && it.returned }

    fun markReturned(ctx: Context, key: String) {
        kept = kept.map { if (it.key == key) it.copy(returned = true) else it }
        runCatching { save(ctx) }
    }

    fun erase(ctx: Context) {
        kept = emptyList()
        opened = null
        file(ctx).delete()
        history = emptyList()
        historyFile(ctx).delete()
        PayEntry.sync(ctx)
    }

    // Cleared by the rider: an empty history, kept as a file so the tickets still live don't begin it again (load).
    fun clearHistory(ctx: Context) {
        history = emptyList()
        runCatching { saveHistory(ctx) }
    }

    private fun saveHistory(ctx: Context) = uk.noammm.kav.ext.Files.replace(historyFile(ctx), RideHistory.text(history).toByteArray())

    private fun save(ctx: Context) {
        // Written beside and moved into place: Kav closed mid-write (another thread's crash, Android ending it) leaves
        // the tickets as they were, not a cut file.
        if (kept.isEmpty()) file(ctx).delete() else uk.noammm.kav.ext.Files.replace(file(ctx), Tickets.text(kept).toByteArray())
        runCatching { scheduleEnd(ctx.applicationContext) }
        // After what the reader is doing now (its drawer tap, its picture): the shortcuts and notification can wait a moment.
        android.os.Handler(android.os.Looper.getMainLooper()).post { PayEntry.sync(ctx) }
    }

    // Each ticket deleted when it ends even with the reader off and Kav closed: Android's alarm at the next end, to
    // TicketEnd. (After a force stop Android drops every alarm of the app until it's opened; then it goes at Kav's next
    // start, and is never shown past its end either way.)
    fun scheduleEnd(ctx: Context) {
        val am = ctx.getSystemService(android.app.AlarmManager::class.java) ?: return
        val pi = android.app.PendingIntent.getBroadcast(ctx, 0, Intent(ctx, TicketEnd::class.java),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val next = kept.minOfOrNull { it.overAt }
        if (next == null) am.cancel(pi) else am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next + 1_000, pi)
    }
}

// A ticket's end (TicketStore.scheduleEnd), a restart or an update: the ended ones deleted, the next end set again.
class TicketEnd : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        runCatching { TicketStore.load(ctx); TicketStore.prune(ctx); TicketStore.scheduleEnd(ctx.applicationContext) }
    }
}
