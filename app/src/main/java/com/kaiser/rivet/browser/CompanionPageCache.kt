package com.kaiser.rivet.browser

import org.json.JSONObject

/** Reuses one companion DOM snapshot across read/find calls until the page itself changes. */
internal class CompanionPageCache {
    data class Loaded(val dom: JSONObject, val document: ReaderDocument)

    private data class Identity(val token: String, val version: Long, val url: String)

    private var identity: Identity? = null
    private var page: JSONObject? = null
    private val documents = HashMap<Boolean, ReaderDocument>()

    suspend fun load(
        token: String,
        version: Long,
        url: String,
        visibleOnly: Boolean,
        fetch: suspend () -> JSONObject,
    ): Loaded {
        val cached = page
        if (cached != null && identity == Identity(token, version, url)) {
            return Loaded(cached, document(cached, cached.optString("url").ifBlank { url }, visibleOnly))
        }
        val dom = fetch()
        val actualUrl = dom.optString("url").ifBlank { url }
        identity = Identity(token, version, actualUrl)
        page = dom
        documents.clear()
        return Loaded(dom, document(dom, actualUrl, visibleOnly))
    }

    fun clear() {
        identity = null
        page = null
        documents.clear()
    }

    private fun document(dom: JSONObject, url: String, visibleOnly: Boolean): ReaderDocument =
        documents.getOrPut(visibleOnly) {
            ReaderExtractor.extract(dom.optString("html"), url, visibleOnly)
        }
}
