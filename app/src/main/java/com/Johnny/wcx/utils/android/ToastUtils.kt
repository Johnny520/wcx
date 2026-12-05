@file:Suppress("NOTHING_TO_INLINE")

package com.Johnny.wcx.utils.android

import android.content.Context
import android.widget.Toast
import com.Johnny.wcx.utils.HostInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

inline fun showToast(context: Context, content: String) {
    // v349 起功能装载跑在后台线程（避免 hook 注册卡主线程 ANR），onEnable 里的
    // Toast 会抛 "Can't toast on a thread that has not called Looper.prepare()"，
    // 而且会把整个 loadFeatures 打断（日志里表现为 failed to load hooks）。
    // 统一在这里兜底：非主线程自动转到主线程弹。
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
        Toast.makeText(context, content, Toast.LENGTH_SHORT).show()
    } else {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { Toast.makeText(context, content, Toast.LENGTH_SHORT).show() }
        }
    }
}
inline fun showToast(content: String) = showToast(HostInfo.application, content)

suspend inline fun showToastSuspend(context: Context, content: String) = withContext(Dispatchers.Main) {
    showToast(context, content)
}

suspend inline fun showToastSuspend(content: String) = withContext(Dispatchers.Main) {
    showToast(content)
}
