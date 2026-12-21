package pl.saab.wis

import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import java.util.Locale

class FaultTraceAssetHandler(
    private val dbProvider: () -> FaultTraceDatabase?
) : WebViewAssetLoader.PathHandler {

    override fun handle(path: String): WebResourceResponse {
        val clean = path.trimStart('/').replace('\\', '/').lowercase(Locale.ROOT)
        if (clean.isEmpty() || clean.contains("..")) return notFound()

        val db = dbProvider() ?: return notFound()
        return try {
            val (mime, bytes) = db.getAsset(clean) ?: return notFound()
            val enc = if (mime == "image/svg+xml" || mime.startsWith("text/")) "utf-8" else null
            WebResourceResponse(mime, enc, ByteArrayInputStream(bytes))
        } catch (_: Exception) {
            notFound()
        }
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
