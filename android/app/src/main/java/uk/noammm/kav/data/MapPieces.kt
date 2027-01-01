package uk.noammm.kav.data

import java.io.File
import java.io.RandomAccessFile

// What has been read of a map's file online, kept: each block at its own place in a file of the same size, which takes only the
// room of the blocks in it (it is sparse), and after them a bit for each block that is there. Every screen's map read the same
// pieces from the network again, a second or more of loading each time. In the cache folder, so Android may take it away whole.
internal class MapPieces(private val file: File, private val size: Long, private val most: Long = 50L shl 20) {
    private val blocks = ((size + BLOCK - 1) / BLOCK).toInt()
    private val bits = size / BLOCK * BLOCK + BLOCK
    private var open: RandomAccessFile? = null
    private var here = java.util.BitSet()

    // These bytes of the map's file: from here, else by get, which is asked for whole blocks. Null where it had none.
    fun read(at: Long, len: Int, get: (Long, Int) -> ByteArray?): ByteArray? {
        val end = minOf(at + len, size)
        if (at < 0 || at >= end) return null
        kept(at, (end - at).toInt())?.let { return it }
        val from = at / BLOCK * BLOCK
        val to = minOf((end + BLOCK - 1) / BLOCK * BLOCK, size)
        val came = get(from, (to - from).toInt()) ?: return null
        if (came.size.toLong() == to - from) keep(from, came)
        return if (came.size < end - from) null else came.copyOfRange((at - from).toInt(), (end - from).toInt())
    }

    // Any trouble with the phone's storage is no trouble for the map: it's read online.
    @Synchronized private fun kept(at: Long, len: Int): ByteArray? = runCatching {
        val f = opened()
        val first = (at / BLOCK).toInt()
        if (here.nextClearBit(first) <= ((at + len - 1) / BLOCK).toInt()) return null
        ByteArray(len).also { f.seek(at); f.readFully(it) }
    }.getOrNull()

    @Synchronized private fun keep(at: Long, bytes: ByteArray) {
        runCatching {
            val f = opened()
            if ((here.cardinality() + bytes.size / BLOCK) * BLOCK.toLong() > most) { f.setLength(0); here.clear() }
            f.seek(at); f.write(bytes)
            // On the storage before the bits say so: a phone that goes off between the two has the block not there, never wrong.
            f.fd.sync()
            val first = (at / BLOCK).toInt()
            here.set(first, first + (bytes.size + BLOCK - 1) / BLOCK)
            val said = here.toByteArray()
            f.seek(bits + first / 8)
            f.write(said, first / 8, said.size - first / 8)
        }
    }

    private fun opened(): RandomAccessFile = open ?: run {
        file.parentFile?.mkdirs()
        val f = RandomAccessFile(file, "rw")
        if (f.length() > bits) here = java.util.BitSet.valueOf(ByteArray(minOf(f.length() - bits, blocks / 8 + 1L).toInt()).also { f.seek(bits); f.readFully(it) })
        open = f
        f
    }

    private companion object { const val BLOCK = 4096 }
}
