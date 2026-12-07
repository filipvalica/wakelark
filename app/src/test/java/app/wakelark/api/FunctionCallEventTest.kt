package app.wakelark.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.sse.EventSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * The bridge never sends `response.function_call.*` events and the client has no tools. If one
 * arrives anyway it must be ignored: no Done, no Error, and the stream still finishes normally.
 * Drives the real listener (a private inner class) through reflection, since the client's
 * constructor needs the Android main looper.
 */
@OptIn(DelicateCoroutinesApi::class)
class FunctionCallEventTest {

    private fun field(owner: Class<*>, name: String) =
        owner.getDeclaredField(name).apply { isAccessible = true }

    @Test fun functionCallEventsAreIgnored() {
        val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val client = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, AssistantApiClient::class.java) as AssistantApiClient

        val events = kotlinx.coroutines.flow.MutableSharedFlow<AssistantApiClient.ApiEvent>(extraBufferCapacity = 64)
        field(AssistantApiClient::class.java, "_events").set(client, events)
        val scopeJob = Job()
        field(AssistantApiClient::class.java, "scope").set(client, CoroutineScope(Dispatchers.Unconfined + scopeJob))
        field(AssistantApiClient::class.java, "responseIds").set(client, ResponseIdKeeper())

        val seen = mutableListOf<AssistantApiClient.ApiEvent>()
        val collector = GlobalScope.launch(Dispatchers.Unconfined) { events.collect { seen += it } }

        try {
            val traceClass = Class.forName("app.wakelark.api.SseRequestTrace")
            val trace = traceClass.declaredConstructors.first().apply { isAccessible = true }.newInstance("t", 0L)
            val listenerClass = Class.forName("app.wakelark.api.AssistantApiClient\$EventSourceListenerImpl")
            val listener = listenerClass.declaredConstructors.first().apply { isAccessible = true }
                .newInstance(client, trace, Request.Builder().url("http://localhost/").build())
            val source = Proxy.newProxyInstance(
                EventSource::class.java.classLoader, arrayOf(EventSource::class.java),
            ) { _, _, _ -> null } as EventSource
            val onEvent = listenerClass.getMethod("onEvent", EventSource::class.java, String::class.java, String::class.java, String::class.java)
            fun send(type: String, data: String) { onEvent.invoke(listener, source, null, type, data) }

            send("response.function_call.delta", """{"type":"response.function_call.delta","delta":{"args":"{\"q\":\"x\"}"}}""")
            send("response.function_call.done", """{"type":"response.function_call.done","function_call":{"name":"search_notes","arguments":"{}"}}""")
            assertTrue("function_call lines must not end or fail the stream: $seen",
                seen.none { it is AssistantApiClient.ApiEvent.Done || it is AssistantApiClient.ApiEvent.Error })

            send("response.output_text.delta", """{"type":"response.output_text.delta","delta":"hi"}""")
            send("response.completed", """{"type":"response.completed","response":{"id":"r1"}}""")
            assertEquals(listOf(AssistantApiClient.ApiEvent.Chunk("hi"), AssistantApiClient.ApiEvent.Done("hi")),
                seen.filter { it is AssistantApiClient.ApiEvent.Chunk || it is AssistantApiClient.ApiEvent.Done })
        } finally {
            collector.cancel()
            scopeJob.cancel()
        }
    }
}
