package uk.noammm.kav.data

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

// A recipe published as a file on GitHub with a detached signature next to it (file.sig). It is checked at most once
// a day and the last good copy is kept on the phone. A copy counts only when its signature checks out against the key
// Kav pins for it, so whoever holds the private half is the only one who can change what Kav does.
internal class SignedFile(private val name: String, private val url: String, private val key: String) {
    // The kept copy, when its signature checks out, handed to take without asking the network.
    fun load(ctx: Context, take: (ByteArray) -> Boolean) {
        val dir = File(ctx.filesDir, name)
        val kept = File(dir, "recipe.json")
        val keptSignature = File(dir, "recipe.json.sig")
        runCatching { if (kept.exists() && keptSignature.exists() && verify(kept.readBytes(), keptSignature.readText())) take(kept.readBytes()) }
    }

    // When the network last answered about it, 0 for never.
    fun checkedAt(ctx: Context): Long = File(File(ctx.filesDir, name), "checked").lastModified()

    // Hands every copy that verifies to take, the kept one first, then the published one at most once a day. take
    // answers whether it used the copy, and only a used copy is kept. Blocks, so off the main thread.
    fun refresh(ctx: Context, take: (ByteArray) -> Boolean) {
        val dir = File(ctx.filesDir, name).apply { mkdirs() }
        val kept = File(dir, "recipe.json")
        val keptSignature = File(dir, "recipe.json.sig")
        val checked = File(dir, "checked")
        load(ctx, take)
        if (!due(checked.lastModified(), System.currentTimeMillis())) return
        val body = get(url) ?: return
        val signature = get("$url.sig")?.toString(Charsets.UTF_8) ?: return
        checked.writeText("")
        if (!verify(body, signature) || !take(body)) return
        if (uk.noammm.kav.ext.Files.replace(kept, body)) uk.noammm.kav.ext.Files.replace(keptSignature, signature.toByteArray())
    }

    // ECDSA P-256 over the file's exact bytes, as `openssl dgst -sha256 -sign` makes it.
    fun verify(body: ByteArray, signature: String): Boolean = runCatching {
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key)))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(pub)
            update(body)
            verify(Base64.getDecoder().decode(signature.trim()))
        }
    }.getOrDefault(false)

    private fun get(url: String): ByteArray? {
        val c = (RiderProxy.open(URL(url)) as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 8000
            setRequestProperty("User-Agent", "Kav (+https://github.com/ImNoammm/kav)")
        }
        return try {
            if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
        } catch (e: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        // Past this age the background check (Checks), which asks daily, can't have been running (phone off or offline,
        // background work held back), so the copy is asked for as Kav opens, the one request an opening can make.
        // Counted from Kav's own install or update when that's later, its built-in values being new then.
        private const val STALE_MS = 3 * DAY_MS

        // A clock set back counts as due too, rather than waiting for it to catch up.
        internal fun due(checkedAt: Long, now: Long): Boolean = now - checkedAt !in 0 until DAY_MS

        fun stale(checkedAt: Long, installedAt: Long, now: Long): Boolean = now - maxOf(checkedAt, installedAt) > STALE_MS
    }
}
