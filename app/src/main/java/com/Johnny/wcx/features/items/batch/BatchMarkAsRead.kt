package com.Johnny.wcx.features.items.batch

import android.content.Context
import androidx.activity.ComponentActivity
import com.Johnny.wcx.features.api.core.WeConversationApi
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.showBatchProgressDialog
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast

@Feature(
    name = "批量标为已读",
    categories = ["批量操作"],
    description = "选择多个好友或群聊后, 将它们的对话一次性标记为已读"
)
object BatchMarkAsRead : ClickableFeature() {

    private const val TAG = "BatchMarkAsRead"

    override val noSwitchWidget = true

    override fun onClick(context: ComponentActivity) {
        val contacts = WeDatabaseApi.getFriends() + WeDatabaseApi.getGroups()

        showComposeDialog(context) {
            ContactsSelector(
                title = "选择要标为已读的对话",
                contacts = contacts,
                initialSelectedWxIds = emptySet(),
                onDismiss = onDismiss,
                onConfirm = { selectedWxIds ->
                    if (selectedWxIds.isEmpty()) {
                        showToast("请选择至少一个对话")
                        return@ContactsSelector
                    }

                    onDismiss()
                    markAsRead(context, selectedWxIds)
                }
            )
        }
    }

    private fun markAsRead(context: Context, wxIds: Set<String>) {
        val total = wxIds.size
        showBatchProgressDialog(
            context = context,
            title = "正在标为已读",
            total = total,
            runningText = { "正在更新未读状态…\n已完成: $it/$total" },
            doneTitle = "操作完成",
            doneText = { "已将 $it/$total 个对话标为已读" },
        ) { update, isCancelled ->
            // These are local DB writes (no server CGI), so no rate-limit pacing is needed.
            var processed = 0
            wxIds.forEach { wxId ->
                if (isCancelled()) return@forEach
                runCatching { WeConversationApi.markAsRead(wxId) }
                    .onFailure { WeLogger.e(TAG, "failed to mark $wxId as read", it) }
                processed++
                update(processed)
            }
            WeConversationApi.reloadConversations()
            processed
        }
    }
}
