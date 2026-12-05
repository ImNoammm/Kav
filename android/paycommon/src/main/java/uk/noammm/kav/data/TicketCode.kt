package uk.noammm.kav.data

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Result
import com.google.zxing.ResultMetadataType
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

// A ticket's code both ways: read from the payment app's screen by Kav payments' reader, and drawn again by Kav from
// what was read. A code is kept only in a way of writing it that reads back exactly as the original did.
internal object TicketCode {
    // The code as a grid of modules, drawn by Kav: the same content, in the kind of code Rav-Pass showed, with its
    // character set where it named one. None for a code Kav couldn't redraw exactly (its kind ends in "!").
    fun matrix(content: String, format: String): BitMatrix? = runCatching {
        if (format.endsWith("!")) return null
        val (kind, charset) = format.split('/', limit = 2).let { it[0] to it.getOrNull(1) }
        val f = if (kind == BarcodeFormat.AZTEC.name) BarcodeFormat.AZTEC else BarcodeFormat.QR_CODE
        val hints = HashMap<EncodeHintType, Any>().apply {
            put(EncodeHintType.MARGIN, 0)
            if (f == BarcodeFormat.QR_CODE) put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M)
            charset?.let { put(EncodeHintType.CHARACTER_SET, it) }
        }
        MultiFormatWriter().encode(content, f, 0, 0, hints)
    }.getOrNull()

    // A quick pass first, as a code drawn sharp on a screen needs; the slower thorough one only when that fails.
    private fun read(px: IntArray, w: Int, h: Int): Result? = read(px, w, h, false) ?: read(px, w, h, true)

    private fun read(px: IntArray, w: Int, h: Int, harder: Boolean): Result? = runCatching {
        MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, px))), buildMap {
            put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE, BarcodeFormat.AZTEC))
            if (harder) put(DecodeHintType.TRY_HARDER, true)
        })
    }.getOrNull()

    @Suppress("UNCHECKED_CAST")
    private fun bytes(r: Result): List<Byte>? =
        (r.resultMetadata?.get(ResultMetadataType.BYTE_SEGMENTS) as? List<ByteArray>)?.flatMap { it.toList() }

    // What a reader gets from the code: its text, its bytes, and whether it declares a character set.
    private fun same(a: Result, b: Result?) = b != null && a.barcodeFormat == b.barcodeFormat && a.text == b.text &&
        bytes(a) == bytes(b) && a.resultMetadata?.get(ResultMetadataType.SYMBOLOGY_IDENTIFIER) == b.resultMetadata?.get(ResultMetadataType.SYMBOLOGY_IDENTIFIER)

    fun pixels(m: BitMatrix, cell: Int = 6): Triple<IntArray, Int, Int> {
        val quiet = 4 * cell
        val w = m.width * cell + 2 * quiet; val h = m.height * cell + 2 * quiet
        val px = IntArray(w * h) { -1 }
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y))
            for (dy in 0 until cell) for (dx in 0 until cell) px[(quiet + y * cell + dy) * w + quiet + x * cell + dx] = 0xFF000000.toInt()
        return Triple(px, w, h)
    }

    // The code read, as the content and kind Kav redraws it from: the first way of writing it that a reader reads back
    // exactly as it read the original (the same text, the same bytes, the same character-set mark). When none does,
    // the kind ends in "!", and Kav doesn't draw it but sends the rider to Rav-Pass's own.
    fun decodePixels(px: IntArray, w: Int, h: Int): Pair<String, String>? = runCatching {
        val r = read(px, w, h) ?: return null
        val f = r.barcodeFormat.name
        val raw = bytes(r)?.toByteArray()?.let { String(it, Charsets.ISO_8859_1) }
        val ways = listOfNotNull(r.text to f, r.text to "$f/UTF-8", raw?.let { it to f }).distinct()
        ways.firstOrNull { (content, kind) ->
            val m = matrix(content, kind) ?: return@firstOrNull false
            val (p, pw, ph) = pixels(m)
            same(r, read(p, pw, ph))
        } ?: (r.text to "$f!")
    }.getOrNull()
}
