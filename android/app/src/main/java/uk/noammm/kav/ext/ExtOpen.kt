package uk.noammm.kav.ext

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import uk.noammm.kav.MainActivity
import uk.noammm.kav.PayEntry
import uk.noammm.kav.ui.PayFor
import uk.noammm.kav.ui.RavPass

// A tap on an extension's own notification that opens Kav and runs one of its actions there, as a tap in Kav does: the
// extensions that hold it first, then Kav's own (Kav.openIntent). Android lets a notification open a screen only
// straight away, never through a service or a receiver, so the tap opens Kav's own screen, which runs the action.
//
// Pay and a ticket go the way Kav's own Pay notification, shortcut and tile already do (PayEntry), so they also work
// when Kav was closed and has to start first. The other actions are kept here in memory under a key no other app can
// guess, and the tap carries only that key: Kav's screen can be opened by any app on the phone, but only a tap made here
// runs anything. A key Kav no longer has (Kav was closed since) just opens Kav.
internal object ExtOpen {
    const val ACTION = "uk.noammm.kav.action.EXTENSION_OPEN"
    private const val EXTRA_KEY = "uk.noammm.kav.EXTENSION_OPEN_KEY"

    // What a notification may open: never one that changes the rider's data (places, saved stops, line alerts).
    val NAMES = setOf("pay", "ticket.open", "stop.open", "line.open", "settings.page.open")

    // How long a tap waits for Kav's extensions to start, as Kav's own Pay tap does (PayEntry).
    private const val WAIT_MS = 6_000L
    private const val KEPT = 64

    private class Asked(val name: String, val args: String, val caller: Namespace?)

    private val asked = object : LinkedHashMap<String, Asked>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Asked>) = size > KEPT
    }

    @Volatile private var waiting: Asked? = null

    fun intent(ctx: Context, name: String, args: String, caller: Namespace?): PendingIntent {
        require(name in NAMES) { "$name can't be opened from a notification: only ${NAMES.joinToString()}" }
        val a = JSONObject(args.ifBlank { "{}" })
        val app = ctx.applicationContext
        val key = java.util.UUID.randomUUID().toString()
        val i = when (name) {
            "pay" -> {
                val s = RavPass.Section.entries.firstOrNull { RavPass.key(it) == a.optString("section", "bus") } ?: RavPass.Section.BUS
                val ride = a.takeIf { it.has("line") || it.has("to") }
                PayEntry.pay(app, s, ride?.let { PayFor(it.optString("line").ifEmpty { null }, it.optJSONObject("to")?.optString("name")?.ifEmpty { null }, it.toString()) })
            }
            "ticket.open" -> PayEntry.ticket(app, a.optString("key").ifEmpty { null })
            else -> {
                synchronized(asked) { asked[key] = Asked(name, a.toString(), caller) }
                Intent(app, MainActivity::class.java).setAction(ACTION).putExtra(EXTRA_KEY, key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return PendingIntent.getActivity(app, key.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    // Kav's screen given one of these: true when it was one, run once the screen is in front.
    fun take(intent: Intent?): Boolean {
        if (intent?.action != ACTION) return false
        val key = intent.getStringExtra(EXTRA_KEY) ?: return true
        waiting = synchronized(asked) { asked.remove(key) }
        return true
    }

    fun resumed(a: Activity) {
        val w = waiting ?: return
        waiting = null
        Thread({
            ExtApp.awaitStarted(WAIT_MS)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching {
                    if (!Actions.take(a, w.name) { JSONObject(w.args) }) Actions.kav(w.name, a, w.args, w.caller)
                }
            }
        }, "kav-extension-open").apply { isDaemon = true }.start()
    }
}
