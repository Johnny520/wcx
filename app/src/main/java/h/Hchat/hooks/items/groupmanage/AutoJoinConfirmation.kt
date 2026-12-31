package h.Hchat.hooks.items.groupmanage

import h.Hchat.utils.HLog
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal object AutoJoinConfirmation {
    private val client = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val groupJump = Regex("weixin://jump/mainframe/[0-9]+(?:@|%40)chatroom")

    // 入群确认只能发一次。响应中的微信跳转地址只用来核对结果。
    private val confirmation = object : RequestBody() {
        override fun contentType() = "application/x-www-form-urlencoded".toMediaType()
        override fun contentLength() = 3L
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8("s=1")
        }
    }

    suspend fun submit(resolvedUrl: String) {
        val request = Request.Builder().url(resolvedUrl).post(confirmation).build()
        val accepted = suspendCancellableCoroutine<Boolean> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resume(false)
                }

                override fun onResponse(call: Call, response: Response) {
                    val success = response.use {
                        it.code == 302 && groupJump.matches(it.header("Location").orEmpty())
                    }
                    continuation.resume(success)
                }
            })
        }
        if (accepted) {
            com.Johnny.wcx.utils.WeLogger.i("Hchat:AutoJoin", "微信已确认入群")
        } else {
            HLog.e("[Hchat:AutoJoin] 未收到微信入群成功响应，请在原邀请中核对")
        }
    }
}
