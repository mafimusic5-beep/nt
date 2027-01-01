package com.v2ray.ang.network

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request

/** A device proof may be transmitted at most once, even on HTTP follow-ups. */
internal class DeviceProofSendGuard {
    private val sent = AtomicBoolean(false)
    fun claim(): Boolean = sent.compareAndSet(false, true)
}

internal fun Request.Builder.singleUseDeviceProof(): Request.Builder =
    tag(DeviceProofSendGuard::class.java, DeviceProofSendGuard())

internal fun OkHttpClient.Builder.preventDeviceProofReplay(): OkHttpClient.Builder =
    addNetworkInterceptor { chain ->
        val request = chain.request()
        val guard = request.tag(DeviceProofSendGuard::class.java)
        if (guard != null && !guard.claim()) {
            throw IOException("Signed device request cannot be transmitted twice")
        }
        chain.proceed(request)
    }