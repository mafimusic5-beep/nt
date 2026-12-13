package com.v2ray.ang.network

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test

class DeviceProofSendGuardTest {
    @Test fun proofIsSingleUse() {
        val first = DeviceProofSendGuard()
        assertTrue(first.claim())
        assertFalse(first.claim())
        assertTrue(DeviceProofSendGuard().claim())
    }

    @Test fun retryAfterZeroCannotResendSignedPost() {
        val count = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/acquire") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            val n = count.incrementAndGet()
            if (n == 1) exchange.responseHeaders.add("Retry-After", "0")
            exchange.sendResponseHeaders(if (n == 1) 503 else 200, -1)
            exchange.close()
        }
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .preventDeviceProofReplay().build()
            fun request() = Request.Builder()
                .url("http://127.0.0.1:${server.address.port}/acquire")
                .singleUseDeviceProof().post("{}".toRequestBody()).build()
            runCatching { client.newCall(request()).execute().use { it.code } }
            assertEquals(1, count.get())
            client.newCall(request()).execute().use { assertEquals(200, it.code) }
            assertEquals(2, count.get())
        } finally {
            server.stop(0)
        }
    }
}