package uk.noammm.kav.ui

import android.content.Context
import uk.noammm.kav.Prefs

// The button back to Kav over Rav-Pass is Kav payments' own (its BackButton, drawn by its reader). Kav only says when it
// is wanted, which Kav payments asks through PayBridge: from a Pay tap that opened Rav-Pass until Kav is in front again.
internal object PayOverlay {
    // The Pay tap the button is for; 0 while Kav is in front. Kept in Kav's prefs (a Kav that Android ended while the
    // rider paid still answers it).
    fun armedAt(ctx: Context) = Prefs.payArmedAt(ctx)
    // Whether Kav's task is in split screen, as Kav's own screen (the task's root) last heard (MainActivity).
    @Volatile var split = false
    // Kav's own screen has been up in this process, so its look and language are set (K, T) for the button to be drawn in.
    @Volatile var looked = false
        private set

    // A Pay tap that opened Rav-Pass.
    fun arm(ctx: Context) = Prefs.setPayArmedAt(ctx, System.currentTimeMillis())

    // Kav is back in front (or the rider turned paying off): the button goes, until the next Pay tap.
    fun disarm(ctx: Context) = Prefs.setPayArmedAt(ctx, 0L)

    fun resumed(ctx: Context, inSplit: Boolean) { disarm(ctx); split = inSplit; looked = true }
}
