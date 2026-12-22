package pl.saab.wis

import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

class WisZipPathHandler(
    private val zipProvider: () -> ZipFile?
) : WebViewAssetLoader.PathHandler {

    override fun handle(path: String): WebResourceResponse {
        val clean = path.trimStart('/').replace('\\', '/').lowercase(Locale.ROOT)
        if (clean.isEmpty() || clean.contains("..")) return notFound()
        if (!clean.startsWith("docs/") && !clean.startsWith("img/")) return notFound()

        val zip = zipProvider() ?: return notFound()
        return try {
            val entry = zip.getEntry(clean) ?: return notFound()
            val rawStream = zip.getInputStream(entry)
            val (mime, enc) = mimeFor(clean)
            val finalStream: InputStream = if (mime == "text/html") {
                fixHtmlIfNeeded(rawStream)
            } else {
                rawStream
            }
            WebResourceResponse(mime, enc, finalStream)
        } catch (_: Exception) {
            notFound()
        }
    }

    private fun fixHtmlIfNeeded(stream: InputStream): InputStream {
        val bytes = stream.use { it.readBytes() }
        if (!TextSanitizer.hasMojibakeSignature(bytes)) {
            return ByteArrayInputStream(bytes)
        }
        val text = bytes.toString(Charsets.UTF_8)
        val fixed = TextSanitizer.fixMojibake(text)
        return if (fixed === text) {
            ByteArrayInputStream(bytes)
        } else {
            ByteArrayInputStream(fixed.toByteArray(Charsets.UTF_8))
        }
    }

    private fun mimeFor(path: String): Pair<String, String?> = when {
        path.endsWith(".html") || path.endsWith(".htm") -> "text/html" to "utf-8"
        path.endsWith(".svg") -> "image/svg+xml" to "utf-8"
        path.endsWith(".png") -> "image/png" to null
        path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg" to null
        path.endsWith(".gif") -> "image/gif" to null
        path.endsWith(".css") -> "text/css" to "utf-8"
        path.endsWith(".js") -> "application/javascript" to "utf-8"
        path.endsWith(".eps") -> "application/postscript" to null
        path.endsWith(".swf") -> "application/x-shockwave-flash" to null
        else -> "application/octet-stream" to null
    }

    private fun notFound(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        404,
        "Not Found",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0))
    )
}
