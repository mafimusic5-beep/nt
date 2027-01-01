package com.v2ray.ang.security

import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.v2ray.ang.handler.EmeryAccessManager
import com.v2ray.ang.network.EmeryBackendClient
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentLinkedQueue

/** Offline debug emulator only. Exercise the actual signed callers, substituting HTTP responses. */
@RunWith(AndroidJUnit4::class)
class SessionResponseTest {
    private data class Reply(val path: String, val code: Int, val body: String,
                             val policy: String? = null, val mime: String = "application/json")

    @Test fun signedSessionRequestsSurviveUpstreamErrors() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedSession") == "1")
        check(Build.HARDWARE == "ranchu")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val network = context.getSystemService(ConnectivityManager::class.java)
        check(network.activeNetwork == null && EmeryAccessManager.loadProfile() == null)
        val api = EmeryBackendClient
        val clients = listOf("client", "heartbeatClient").map { name ->
            api.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(api) as OkHttpClient
        }
        val field = OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }
        val originals = clients.map { it.interceptors }
        val session = "qa-fixture-0123456789"
        val replies = ConcurrentLinkedQueue<Reply>()
        val fixture = Interceptor { chain ->
            val request = chain.request()
            val reply = checkNotNull(replies.poll())
            check(request.method == "POST" && request.url.encodedPath == "/api/vpn/session/${reply.path}")
            check(!request.header("X-Emery-Signature").isNullOrBlank())
            val body = Buffer().also { checkNotNull(request.body).writeTo(it) }
            val json = JSONObject(body.readUtf8())
            if (reply.policy != null) {
                check(json.getLong("server_id") == 2L && json.getString("traffic_policy") == reply.policy)
            } else {
                check(json.getString("session_id") == session)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(reply.code).message("fixture").body(reply.body.toResponseBody(reply.mime.toMediaType())).build()
        }
        try {
            clients.forEach { field.set(it, listOf(fixture)) }
            runBlocking {
                for ((mime, body) in listOf("text/plain" to "Server Error", "text/html" to "<html>500</html>",
                    "application/json" to "\"Server Error\"")) {
                    replies.add(Reply("acquire", 500, body, "international", mime))
                    assertEquals("http_500", api.connectServer("QA", 2L, "international").exceptionOrNull()?.message)
                }
                Log.i("SkSessionQA", "PASS 500 text, HTML and JSON string on acquire")
                replies.add(Reply("acquire", 200, """{"ok":true}""", "russia"))
                assertEquals("invalid_session_response", api.connectServer("QA", 2L, "russia").exceptionOrNull()?.message)
                replies.add(Reply("acquire", 200,
                    """{"ok":true,"server_id":2,"import_text":"fixture","session_id":"$session"}""", "russia"))
                assertEquals(session, api.connectServer("QA", 2L, "russia").getOrThrow().sessionId)
                Log.i("SkSessionQA", "PASS incomplete then valid lease, both policy values on wire")
                for ((code, reason, result) in listOf(
                    Triple(503, "expired", "http_503"),
                    Triple(401, "assignment_install_in_progress", "invalid_or_expired_key"),
                    Triple(409, "vpn_session_expired", "vpn_session_expired")
                )) {
                    replies.add(Reply("heartbeat", code, """{"reason":"$reason"}"""))
                    assertEquals(result, api.heartbeatVpnSession("QA", session).exceptionOrNull()?.message)
                }
                Log.i("SkSessionQA", "PASS preserve heartbeat status 503, 401, 409")
                replies.add(Reply("release", 500, "Server Error", mime = "text/plain"))
                assertEquals("http_500", api.releaseVpnSession("QA", session).exceptionOrNull()?.message)
                replies.add(Reply("release", 200, """{"ok":true}"""))
                api.releaseVpnSession("QA", session).getOrThrow()
                assertTrue(replies.isEmpty())
                assertNull(network.activeNetwork)
                Log.i("SkSessionQA", "PASS release 500 then success, guest offline")
            }
        } finally {
            clients.forEachIndexed { i, client -> field.set(client, originals[i]) }
        }
    }
}
