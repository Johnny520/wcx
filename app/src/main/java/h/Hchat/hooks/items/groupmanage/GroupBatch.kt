package h.Hchat.hooks.items.groupmanage

import h.Hchat.hooks.api.model.WeChatContact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

internal data class GroupCandidates(val account: String, val groups: List<WeChatContact>)

internal enum class GroupBatchStep { SUBMITTED, FAILED, CHAT_CLEAR_FAILED, CHAT_CLEAR_ONLY }

internal enum class GroupBatch {
    DELETE, SAVE;

    suspend fun scan(): GroupCandidates = withContext(Dispatchers.IO) {
        val account = currentGroupAccount()
        if (account.isBlank()) throw GroupAccountUnavailableException()
        val groups = when (this@GroupBatch) {
            DELETE -> InvalidGroups.scan(account)
            SAVE -> SaveGroups.scan(account)
        }
        if (currentGroupAccount() != account) throw GroupAccountChangedException()
        GroupCandidates(account, groups.distinctBy { it.wxId })
    }

    suspend fun execute(
        candidates: GroupCandidates,
        ids: Set<String>,
        stopped: () -> Boolean,
        deleteChatRecords: Boolean = false,
        onProgress: (Int) -> Unit
    ): String {
        val job = currentCoroutineContext().job
        if (!running.compareAndSet(null, job)) return "正在处理其他群聊，请稍后重试"
        try {
            val account = candidates.account
            val valid = withContext(Dispatchers.IO) {
                val available = candidates.groups.asSequence().filter { it.isGroup() }.mapTo(hashSetOf()) { it.wxId }
                account.isNotBlank() && account == currentGroupAccount() && ids.isNotEmpty() &&
                    available.containsAll(ids) && when (this@GroupBatch) {
                        DELETE -> InvalidGroups.validate(account, ids)
                        SAVE -> SaveGroups.validate(account, ids)
                    }
            }
            if (stopped()) return "已停止"
            if (!valid) return "账号或群聊状态已变化，请重新扫描"

            // 提交前逐个复核，停止时允许当前微信调用返回，保留准确的进度。
            for ((index, id) in ids.withIndex()) {
                if (stopped()) return "已停止"
                if (index > 0) delay(500L)
                val result = withContext(Dispatchers.IO) {
                    val task = coroutineContext.job
                    val canContinue = {
                        task.ensureActive()
                        !stopped()
                    }
                    if (!canContinue()) return@withContext GroupBatchStep.FAILED
                    when (this@GroupBatch) {
                        DELETE -> InvalidGroups.delete(account, id, deleteChatRecords, canContinue)
                        SAVE -> if (SaveGroups.save(account, id, canContinue)) {
                            GroupBatchStep.SUBMITTED
                        } else {
                            GroupBatchStep.FAILED
                        }
                    }
                }
                if (result == GroupBatchStep.SUBMITTED) onProgress(index + 1)
                if (result == GroupBatchStep.CHAT_CLEAR_ONLY) {
                    return "第 ${index + 1} 个群的聊天记录清理请求已提交，群聊移除未完成，请重新扫描"
                }
                if (stopped()) return "已停止"
                if (result == GroupBatchStep.CHAT_CLEAR_FAILED) {
                    return "第 ${index + 1} 个群的聊天记录清理请求提交失败，已停止，请重试"
                }
                if (result == GroupBatchStep.FAILED) return "第 ${index + 1} 个群未处理完成，已停止，请重新扫描"
            }
            return if (this == DELETE && deleteChatRecords) {
                "已全部提交，聊天记录由微信在后台清理"
            } else {
                "已全部提交"
            }
        } finally {
            running.compareAndSet(job, null)
        }
    }

    companion object {
        private val running = AtomicReference<Job?>()

        fun cancel() {
            running.get()?.cancel()
        }
    }
}
