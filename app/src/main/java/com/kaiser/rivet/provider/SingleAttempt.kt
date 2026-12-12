package com.kaiser.rivet.provider

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink

// A 503 with Retry-After: 0 can replay a POST even with connection retries off.
internal object SingleAttempt : CoroutineContext.Element, CoroutineContext.Key<SingleAttempt> {
    override val key: CoroutineContext.Key<SingleAttempt> get() = this
    private val background = Dispatcher()

    fun call(client: OkHttpClient, request: Request, isolated: Boolean = true): Call {
        val body = requireNotNull(request.body)
        val once = object : RequestBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
            override fun isOneShot() = true
        }
        val transport = client.newBuilder().apply { if (isolated) dispatcher(background) }
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
        return transport.newCall(request.newBuilder().method(request.method, once).build())
    }
}

// One user gesture permits one stream, even if a provider adapter tries an alternate payload.
internal class SingleReply(val maxBytes: Int) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SingleReply>
    private val started = AtomicBoolean()

    fun claim() {
        check(started.compareAndSet(false, true)) { "This request already started." }
    }
}
