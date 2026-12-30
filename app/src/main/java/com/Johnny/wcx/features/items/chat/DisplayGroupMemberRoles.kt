package com.Johnny.wcx.features.items.chat

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.graphics.toColorInt
import com.Johnny.wcx.loader.compat.XC_MethodHook
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.api.core.WeConversationApi
import com.Johnny.wcx.features.api.ui.WeChatMessageViewApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.collections.LruCache
import com.Johnny.wcx.utils.unreachable
import kotlin.math.roundToInt

@Feature(name = "显示群成员身份", categories = ["聊天"], description = "在群聊中显示群成员的身份: 群主, 管理员, 成员")
object DisplayGroupMemberRoles : ClickableFeature(), IResolveDex,
    WeChatMessageViewApi.ICreateViewListener {

    private val methodGetChatroomData by dexMethod {
        matcher {
            usingEqStrings("MicroMsg.ChatRoomMember", "getChatroomData hashMap is null!")
        }
    }

    // Pair<groupId: String, sender: String>, type: Int (1=owner, 2=admin, 3=member)
    private val resolvedRoles = LruCache<Pair<String, String>, Int>()

    override fun onEnable() {
        WeChatMessageViewApi.addListener(this)
    }

    override fun onDisable() {
        WeChatMessageViewApi.removeListener(this)
    }

    private const val DEFAULT_OWNER_BG = "#FFFFC107"
    private const val DEFAULT_ADMIN_BG = "#FF2196F3"
    private const val DEFAULT_MEMBER_BG = "#FF9E9E9E"
    private const val DEFAULT_OWNER_FG = "#FFFFFFFF"
    private const val DEFAULT_ADMIN_FG = "#FFFFFFFF"
    private const val DEFAULT_MEMBER_FG = "#FFFFFFFF"

    private var ownerBg by WePrefs.prefOption("group_role_owner_bg", DEFAULT_OWNER_BG)
    private var adminBg by WePrefs.prefOption("group_role_admin_bg", DEFAULT_ADMIN_BG)
    private var memberBg by WePrefs.prefOption("group_role_member_bg", DEFAULT_MEMBER_BG)
    private var ownerFg by WePrefs.prefOption("group_role_owner_fg", DEFAULT_OWNER_FG)
    private var adminFg by WePrefs.prefOption("group_role_admin_fg", DEFAULT_ADMIN_FG)
    private var memberFg by WePrefs.prefOption("group_role_member_fg", DEFAULT_MEMBER_FG)
    private var ownerText by WePrefs.prefOption("group_role_owner_text", "群主")
    private var adminText by WePrefs.prefOption("group_role_admin_text", "管理员")
    private var memberText by WePrefs.prefOption("group_role_member_text", "成员")

    private var showMember by WePrefs.prefOption("group_role_show_member", true)

    private fun parseColor(value: String, fallback: String): Int =
        runCatching { value.toColorInt() }.getOrElse { fallback.toColorInt() }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var ob by remember { mutableStateOf(ownerBg) }
            var ab by remember { mutableStateOf(adminBg) }
            var mb by remember { mutableStateOf(memberBg) }
            var of by remember { mutableStateOf(ownerFg) }
            var af by remember { mutableStateOf(adminFg) }
            var mf by remember { mutableStateOf(memberFg) }
            var ot by remember { mutableStateOf(ownerText) }
            var at by remember { mutableStateOf(adminText) }
            var mt by remember { mutableStateOf(memberText) }
            var showMem by remember { mutableStateOf(showMember) }

            AlertDialogContent(
                title = { Text("显示群成员身份") },
                text = {
                    DefaultColumn(Modifier.verticalScroll(rememberScrollState())) {
                        ListItem(
                            modifier = Modifier.clickable { showMem = !showMem },
                            trailingContent = { Switch(showMem, null) },
                            headlineContent = { Text("显示「成员」标签") },
                        )
                        TextField(
                            label = { Text("群主 | 背景色") },
                            value = ob,
                            onValueChange = { ob = it })
                        TextField(
                            label = { Text("群主 | 前景色") },
                            value = of,
                            onValueChange = { of = it })
                        TextField(
                            label = { Text("管理员 | 背景色") },
                            value = ab,
                            onValueChange = { ab = it })
                        TextField(
                            label = { Text("管理员 | 前景色") },
                            value = af,
                            onValueChange = { af = it })
                        TextField(
                            label = { Text("成员 | 背景色") },
                            value = mb,
                            onValueChange = { mb = it })
                        TextField(
                            label = { Text("成员 | 前景色") },
                            value = mf,
                            onValueChange = { mf = it })
                        TextField(
                            label = { Text("群主 | 文本") },
                            value = ot,
                            onValueChange = { ot = it })
                        TextField(
                            label = { Text("管理员 | 文本") },
                            value = at,
                            onValueChange = { at = it })
                        TextField(
                            label = { Text("成员 | 文本") },
                            value = mt,
                            onValueChange = { mt = it })
                    }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
                confirmButton = {
                    Button(onClick = {
                        ownerBg = ob
                        adminBg = ab
                        memberBg = mb
                        ownerFg = of
                        adminFg = af
                        memberFg = mf
                        showMember = showMem
                        ownerText = ot
                        adminText = at
                        memberText = mt
                        onDismiss()
                    }) { Text("确定") }
                })
        }
    }

    override fun onCreateView(
        param: XC_MethodHook.MethodHookParam,
        view: View
    ) {
        val msgInfo = WeChatMessageViewApi.getMsgInfoFromParam(param)
        if (!msgInfo.isInGroupChat) return
        if (msgInfo.isSend != 0) return
        val sender = runCatching { msgInfo.sender }.getOrNull() ?: return
        val groupId = msgInfo.talker

        val role = resolvedRoles.getOrPut(groupId to sender) {
            val group = WeConversationApi.getGroup(groupId)
            val senderIsGroupOwner = group.reflekt()
                .firstField {
                    name = "field_roomowner"
                    superclass()
                }
                .get() as? String? == sender

            if (senderIsGroupOwner) return@getOrPut 1

            val memberData = methodGetChatroomData.method.invoke(group, sender) ?: return
            val memberRoleFlags = memberData.reflekt()
                .firstField {
                    type = Int::class
                }
                .get()!! as Int
            val senderIsGroupManager = memberRoleFlags and 2048 != 0

            return@getOrPut if (senderIsGroupManager) 2 else 3
        }

        // "成员" badge is optional; when hidden, leave the name untouched so downstream
        // hooks (e.g. LimitGroupMemberNicknameLength) see no role ReplacementSpan prefix.
        if (role == 3 && !showMember) return

        val tag = view.tag
        val textView = tag.reflekt()
            .firstField {
                name = "userTV"
                superclass()
            }
            // might be null and throw NPE, although it doesn't affect functionality, I don't want it to litter the error logs
            .get() as? TextView? ?: return
        // 消息 View 复用时 onCreateView 可能在同一 TextView 上重复触发；
        // 先剥离之前加过的身份胶囊，避免「成员 成员 成员 …」层层叠加。
        val displayName = stripRoleBadges(textView.text)

        val roleText = when (role) {
            1 -> ownerText
            2 -> adminText
            3 -> memberText
            else -> unreachable()
        }

        val sb = SpannableStringBuilder()
        sb.append(roleText)
        sb.append(" ")
        sb.append(displayName)

        val bgColor = when (role) {
            1 -> parseColor(ownerBg, DEFAULT_OWNER_BG)
            2 -> parseColor(adminBg, DEFAULT_ADMIN_BG)
            3 -> parseColor(memberBg, DEFAULT_MEMBER_BG)
            else -> unreachable()
        }

        val fgColor = when (role) {
            1 -> parseColor(ownerFg, DEFAULT_OWNER_FG)
            2 -> parseColor(adminFg, DEFAULT_ADMIN_FG)
            3 -> parseColor(memberFg, DEFAULT_MEMBER_FG)
            else -> unreachable()
        }

        sb.setSpan(
            RoleBadgeSpan(
                backgroundColor = bgColor,
                textColor = fgColor,
                cornerRadius = 16f,
                padding = 10f
            ),
            0,
            roleText.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        textView.text = sb
    }
}

/**
 * 消息 View 每次绑定/复用都会触发 onCreateView，而原文本里可能还留着上一次
 * 加的身份胶囊。用专用 Span 作为标记，剥离所有历史身份标签（群主/管理员/成员
 * 或用户自定义文案），且不影响昵称上的其它 Span。
 */
private fun stripRoleBadges(text: CharSequence): CharSequence {
    if (text !is Spanned) return text
    val spans = text.getSpans(0, text.length, RoleBadgeSpan::class.java)
    if (spans.isEmpty()) return text
    val out = SpannableStringBuilder(text)
    spans.sortedByDescending { out.getSpanStart(it) }.forEach { span ->
        val start = out.getSpanStart(span)
        if (start < 0) return@forEach
        var end = out.getSpanEnd(span)
        if (end < out.length && out[end] == ' ') end++
        out.delete(start, end)
        out.removeSpan(span)
    }
    return out
}

private class RoleBadgeSpan(
    private val backgroundColor: Int,
    private val textColor: Int,
    private val cornerRadius: Float = 12f,
    private val padding: Float = 16f
) : ReplacementSpan() {

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?
    ): Int {
        return (paint.measureText(text, start, end) + padding * 2).roundToInt()
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint
    ) {
        val width = paint.measureText(text, start, end)
        val previousColor = paint.color

        val rect = RectF(x, top.toFloat(), x + width + padding * 2, bottom.toFloat())

        paint.color = backgroundColor
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)

        paint.color = textColor
        canvas.drawText(text, start, end, x + padding, y.toFloat(), paint)
        paint.color = previousColor
    }
}
