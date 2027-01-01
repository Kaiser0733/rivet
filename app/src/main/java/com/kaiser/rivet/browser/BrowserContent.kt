package com.kaiser.rivet.browser

import java.util.Locale

/**
 * Content sniffing shared by the reader, WebView fallback and Firefox relay.
 * A PDF is never returned as decoded text; callers get a structured note with
 * the URL, content type, size and the preinstalled pypdf extraction command.
 */
internal object BrowserContent {
    const val PDF_MIME = "application/pdf"

    fun isPdfType(contentType: String?): Boolean {
        val type = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return false
        return type == PDF_MIME || type == "application/x-pdf" || type.endsWith("+pdf")
    }

    fun startsWithPdf(bytes: ByteArray?): Boolean =
        bytes != null && bytes.size >= 5 &&
            bytes[0] == '%'.code.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[4] == '-'.code.toByte()

    fun startsWithPdf(text: String?): Boolean = text != null && text.startsWith("%PDF-")

    fun isPdfAddress(url: String): Boolean {
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        val path = uri.path.orEmpty().lowercase(Locale.ROOT)
        return path.endsWith(".pdf") || uri.query.orEmpty().lowercase(Locale.ROOT).contains("format=pdf")
    }

    fun isPdf(contentType: String?, url: String? = null, prefix: ByteArray? = null,
               text: String? = null): Boolean =
        isPdfType(contentType) || startsWithPdf(prefix) || startsWithPdf(text) ||
            (url != null && isPdfAddress(url))

    fun note(url: String, title: String = "", contentType: String? = PDF_MIME, bytes: Long? = null): String {
        val name = title.ifBlank {
            runCatching { java.net.URI(url).path.substringAfterLast('/') }.getOrNull().orEmpty()
        }.ifBlank { "document.pdf" }
        val type = contentType?.substringBefore(';')?.trim()?.ifBlank { PDF_MIME } ?: PDF_MIME
        val size = bytes?.takeIf { it >= 0 }?.let { " ($it bytes)" } ?: ""
        val quoted = shellQuote(name)
        val quotedUrl = shellQuote(url)
        return "PDF document: $name — $type$size. Rivet's browser does not extract PDF text automatically. " +
            "Download it and extract with python3 and pypdf (preinstalled): " +
            "curl -o $quoted $quotedUrl && python3 -c \"from pypdf import PdfReader; " +
            "print('\\n'.join((p.extract_text() or '') for p in PdfReader($quoted).pages))\""
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
