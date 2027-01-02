package uk.noammm.kav.map

// The buffers the map's pictures go into (RustMap.onPicture). The window may take the newest at any moment, and may still be drawing the ones it took
// last: none of these is drawn into again yet, else the glass would show a later moment than the map and jump back.
internal class Ring<B>(private val buffers: List<B>) {
    private var newest = -1
    private val taken = ArrayDeque<Int>()

    // Whether number `at` is one of them, done by now.
    @Synchronized fun came(at: Int) = (at in buffers.indices).also { if (it) newest = at }
    // The newest, once; null when the window has it already.
    @Synchronized fun <T> take(use: (B) -> T): T? {
        val b = buffers.getOrNull(newest) ?: return null
        taken += newest
        newest = -1
        if (taken.size > KEPT) taken.removeFirst()
        return use(b)
    }
    // A bit for each that isn't to be drawn into.
    @Synchronized fun busy() = (taken + newest).filter { it >= 0 }.fold(0) { all, at -> all or (1 shl at) }
    @Synchronized fun end(drop: (B) -> Unit) { newest = -1; buffers.forEach(drop) }

    companion object {
        // The frame being put together, the one being drawn, and two the GPU or the screen has.
        const val KEPT = 4
    }
}
