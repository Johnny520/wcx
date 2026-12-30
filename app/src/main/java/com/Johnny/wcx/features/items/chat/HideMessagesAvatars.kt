package com.Johnny.wcx.features.items.chat

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.Johnny.wcx.loader.compat.XC_MethodHook
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.api.ui.WeChatMessageViewApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog

@Feature(name = "隐藏消息头像", categories = ["聊天"], description = "隐藏消息的用户头像 (Telegram 风格)")
object HideMessagesAvatars : ClickableFeature(), WeChatMessageViewApi.ICreateViewListener {

    var hideIncoming by prefOption("chat_hide_avatar_incoming", true)
    private var hideOutgoing by prefOption("chat_hide_avatar_outgoing", false)

    private const val MASK_LAYOUT_CLASS = "com.tencent.mm.ui.base.MaskLayout"

    // Remembers the original width of each avatar MaskLayout we shrink, so it can be restored
    // when a recycled row should show its avatar again. Keyed weakly on the mask view itself.
    private val originalMaskWidths = java.util.WeakHashMap<View, Int>()

    override fun onEnable() {
        WeChatMessageViewApi.addListener(this)
    }

    override fun onDisable() {
        WeChatMessageViewApi.removeListener(this)
    }

    override fun onCreateView(param: XC_MethodHook.MethodHookParam, view: View) {
        val tag = view.tag
        val msgInfo = WeChatMessageViewApi.getMsgInfoFromParam(param)

        val hide = if (msgInfo.isSelfSender) {
            hideOutgoing
        } else {
            !msgInfo.isInGroupChat && hideIncoming
        }

        val avatar = tag.reflekt()
            .firstField {
                name = "avatarIV"
                superclass()
            }.get() as? View? ?: return

        val parent = avatar.parent as? ViewGroup ?: return

        if (parent.javaClass.name == MASK_LAYOUT_CLASS) {
            // The avatar is wrapped in a MaskLayout (R.id.bk4) with a fixed 52dp size. In
            // RelativeLayout-based rows (text, image, voice) sibling views are anchored
            // toRightOf/toLeftOf this mask, so setting it GONE collapses the anchor to the
            // edge and shifts the whole bubble. Instead, keep the mask visible but shrink it
            // to zero width: the anchor stays valid while the avatar space disappears. This
            // behaves identically to GONE inside LinearLayout rows (e.g. incoming video).
            //
            // WeChat resets the avatar's visibility on every bind but never its width, so the
            // original width is remembered and restored on rows that should keep the avatar.
            val lp = parent.layoutParams
            if (hide) {
                originalMaskWidths.getOrPut(parent) { lp.width }
                lp.width = 0
                parent.layoutParams = lp
                avatar.visibility = View.GONE
            } else {
                originalMaskWidths.remove(parent)?.let { orig ->
                    lp.width = orig
                    parent.layoutParams = lp
                }
            }
        } else if (hide) {
            // The avatar is a direct child of the message row (e.g. outgoing video). A GONE
            // child collapses correctly in the row's LinearLayout. Visibility is restored by
            // WeChat itself on subsequent binds.
            avatar.visibility = View.GONE
        }
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var incoming by remember { mutableStateOf(hideIncoming) }
            var outgoing by remember { mutableStateOf(hideOutgoing) }

            AlertDialogContent(
                title = { Text("隐藏消息头像") },
                text = {
                    DefaultColumn {
                        ListItem(
                            modifier = Modifier.clickable { incoming = !incoming },
                            trailingContent = { Switch(checked = incoming, onCheckedChange = { incoming = it }) },
                            supportingContent = { Text("仅在私聊中隐藏对方的用户头像") },
                            headlineContent = { Text("隐藏私聊对方头像") },
                        )
                        ListItem(
                            modifier = Modifier.clickable { outgoing = !outgoing },
                            trailingContent = { Switch(checked = outgoing, onCheckedChange = { outgoing = it }) },
                            supportingContent = { Text("隐藏自己发出的消息的用户头像") },
                            headlineContent = { Text("隐藏发送消息头像") },
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        hideIncoming = incoming
                        hideOutgoing = outgoing
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }
}
