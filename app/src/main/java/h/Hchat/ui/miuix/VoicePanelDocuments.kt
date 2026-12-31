package h.Hchat.ui.miuix

import android.app.Activity
import android.content.Intent
import android.net.Uri
import h.Hchat.hooks.items.conversationgroup.ConversationGroupFileResultHooks
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal suspend fun pickVoiceDocuments(
    activity: Activity,
    mime: String,
    multiple: Boolean = false,
    createName: String? = null
): List<Uri> = withContext(Dispatchers.Main.immediate) {
    val action = if (createName == null) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT
    val intent = Intent(action).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = mime
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
        if (createName != null) putExtra(Intent.EXTRA_TITLE, createName)
    }.preferSystemDocumentsUi(activity)
    VoicePanelDocuments.choose(activity, intent)
}

internal object VoicePanelDocuments {
    private data class Request(
        val owner: WeakReference<Activity>,
        val result: CancellableContinuation<List<Uri>>
    )

    private val pending = ConcurrentHashMap<Int, Request>()
    private val codes = AtomicInteger(0x7b10)
    private val hooks = ConversationGroupFileResultHooks(::deliver) { activity, code ->
        deliver(activity, code, Activity.RESULT_CANCELED, null)
    }

    suspend fun choose(activity: Activity, intent: Intent): List<Uri> {
        check(!activity.isFinishing && !activity.isDestroyed && hooks.ensure(activity.javaClass)) {
            "无法打开文件选择器"
        }
        return suspendCancellableCoroutine { continuation ->
            val code = codes.updateAndGet { if (it >= 0x7bff) 0x7b10 else it + 1 }
            val request = Request(WeakReference(activity), continuation)
            check(pending.putIfAbsent(code, request) == null)
            continuation.invokeOnCancellation { pending.remove(code, request) }
            try {
                activity.startActivityForResult(intent, code)
            } catch (error: Exception) {
                if (pending.remove(code, request)) continuation.resumeWithException(error)
            }
        }
    }

    private fun deliver(activity: Activity, code: Int, result: Int, data: Intent?) {
        val request = pending[code] ?: return
        if (request.owner.get() !== activity || !pending.remove(code, request)) return
        try {
            val uris = linkedSetOf<Uri>()
            if (result == Activity.RESULT_OK && data != null) {
                data.data?.let { uris += it }
                data.clipData?.let { clips ->
                    repeat(clips.itemCount) { index -> clips.getItemAt(index).uri?.let { uris += it } }
                }
            }
            request.result.resume(uris.toList())
        } catch (error: Exception) {
            request.result.resumeWithException(error)
        }
    }

    fun clear() {
        hooks.clear()
        pending.values.forEach { it.result.cancel() }
        pending.clear()
    }
}
