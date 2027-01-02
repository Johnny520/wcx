package com.Johnny.wcx.ui.content

import android.content.Context
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.Johnny.wcx.ui.utils.ShowComposeDialogScope
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToastSuspend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "BatchProgress"

/**
 * 批量操作统一进度弹窗内容（供回调式后台任务复用，如批量删除朋友圈）。
 *
 * 状态由调用方在主线程更新；[onCancel] 用于请求优雅中止（不要硬 cancel 正在执行的
 * DB / CGI 调用，由循环体在安全点检查取消标记后退出）。
 */
@Composable
fun ShowComposeDialogScope.BatchProgressContent(
    title: String,
    doneTitle: String,
    total: Int,
    completed: MutableIntState,
    done: MutableState<Boolean>,
    runningText: (Int) -> String,
    doneText: (Int) -> String,
    onCancel: (() -> Unit)? = null,
    onClose: () -> Unit = onDismiss,
) {
    val completedValue by completed
    val isDone by done
    AlertDialogContent(
        title = { Text(if (isDone) doneTitle else title) },
        text = {
            DefaultColumn {
                Text(if (isDone) doneText(completedValue) else runningText(completedValue))
                LinearWavyProgressIndicator(
                    progress = {
                        if (total <= 0) 1f else completedValue.coerceIn(0, total).toFloat() / total
                    }
                )
            }
        },
        dismissButton = if (!isDone && onCancel != null) {
            { TextButton(onCancel) { Text("终止") } }
        } else null,
        confirmButton = if (isDone) {
            { Button(onClose) { Text("关闭") } }
        } else null,
    )
}

/**
 * 协程式批量操作统一进度弹窗：后台执行 [work]，主线程渲染进度并支持优雅终止。
 *
 * - [work] 运行在 Dispatchers.IO，通过 [update] 上报已完成数，通过 [isCancelled] 判断终止请求；
 * - [work] 的返回值作为最终完成数；异常会记录日志、给用户 Toast 反馈并保持已完成进度；
 * - 原有风控间隔 / 删除逻辑全部由调用方保留，本函数只负责进度与取消 UI。
 */
fun showBatchProgressDialog(
    context: Context,
    title: String,
    total: Int,
    runningText: (Int) -> String,
    doneText: (Int) -> String,
    doneTitle: String = "操作完成",
    work: suspend (update: (Int) -> Unit, isCancelled: () -> Boolean) -> Int,
) {
    val cancelled = AtomicBoolean(false)
    val updates = MutableSharedFlow<Int>(extraBufferCapacity = 64)

    showComposeDialog(context, directlyDismissable = false) {
        val completed = remember { mutableIntStateOf(0) }
        val doneState = remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            updates.collect { completed.intValue = it }
        }
        LaunchedEffect(Unit) {
            val final = withContext(Dispatchers.IO) {
                try {
                    work(
                        { c -> updates.tryEmit(c) },
                        { cancelled.get() },
                    )
                } catch (e: Exception) {
                    WeLogger.e(TAG, "batch operation failed: $title", e)
                    showToastSuspend(context, "操作异常：${e.message}")
                    completed.intValue
                }
            }
            updates.tryEmit(final)
            doneState.value = true
        }

        BatchProgressContent(
            title = title,
            doneTitle = doneTitle,
            total = total,
            completed = completed,
            done = doneState,
            runningText = runningText,
            doneText = doneText,
            onCancel = { cancelled.set(true) },
        )
    }
}
