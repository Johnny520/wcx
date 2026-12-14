package com.Johnny.wcx.features.items.chat

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.Johnny.wcx.dexkit.dsl.DexClassDelegate
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexClass
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.strings.isGroupChatWxId
import dev.ujhhgtg.reflekt.reflekt
import java.util.concurrent.ConcurrentHashMap

/**
 * 群聊备注优先显示。
 *
 * 很多人给群起的名字很随意（「3号楼」「临时群」），真正可读的名字写在「群备注」里。
 * 微信原生会话列表只显示群名，这里在会话列表绑定完成后把群名替换成群备注
 * （没有备注时保持原样）。
 *
 * 只改显示文本，不动数据；并发下用一份带过期时间的缓存避免每次 row 绑定都查库。
 */
@Feature(
    name = "群聊备注优先显示",
    categories = ["聊天"],
    description = "会话列表里的群聊优先显示你设置的「群备注」，没有备注时照常显示群名",
)
object GroupRemarkTitle : SwitchFeature(), IResolveDex {

    private const val TAG = "GroupRemarkTitle"

    override val defaultEnabled = true

    /** 微信主页两套会话列表 adapter 之一（ConversationWithCacheAdapter），getView 日志串在 ui.conversation 内唯一。 */
    private val classConversationAdapter by dexClass(allowFailure = true) {
        matcher {
            usingStrings("[getView] position=")
        }
    }

    /** 主页的 MVVM adapter（8.0.81 = zt5.a1）。 */
    private val classMvvmConversationAdapter by dexClass(allowFailure = true) {
        matcher {
            usingEqStrings("MicroMsg.ConversationAdapter.MvvmConversationAdapter")
        }
    }

    private class Cached(val remark: String, val at: Long)

    /** talker → 群备注（空串 = 无备注），60 秒过期，用户新加备注后很快能看到。 */
    private val remarkCache = ConcurrentHashMap<String, Cached>()
    private const val CACHE_MS = 60_000L

    override fun onEnable() {
        hookAdapter(classConversationAdapter)
        hookAdapter(classMvvmConversationAdapter)
    }

    override fun onDisable() {
        remarkCache.clear()
    }

    private fun hookAdapter(adapter: DexClassDelegate) {
        if (adapter.isPlaceholder) return
        runCatching {
            adapter.reflekt().firstMethod { name = "getView"; parameterCount = 3 }.hookAfter {
                val row = result as? View ?: return@hookAfter
                val position = args.getOrNull(0) as? Int ?: return@hookAfter

                val conversation = runCatching {
                    thisObject.reflekt()
                        .firstMethod { name = "getItem"; parameterCount = 1 }
                        .invoke(position)
                }.getOrNull() ?: return@hookAfter

                // 8.0.81：会话模型拆成 m4→i9→tm.j2，field_username 不在字段链上；
                // getKey() 内部就是取 field_username，跨版本都能用。
                val talker = runCatching {
                    conversation.reflekt()
                        .firstMethodOrNull { name = "getKey"; parameterCount = 0 }
                        ?.invoke() as? String
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@hookAfter

                if (!talker.isGroupChatWxId) return@hookAfter

                val remark = remarkOf(talker)
                if (remark.isEmpty()) return@hookAfter

                applyRemarkToRow(row, remark)
            }
        }.onFailure { WeLogger.w(TAG, "hook adapter getView 失败", it) }
    }

    private fun remarkOf(talker: String): String {
        val now = System.currentTimeMillis()
        remarkCache[talker]?.let { hit ->
            if (now - hit.at < CACHE_MS) return hit.remark
        }
        val remark = runCatching { WeDatabaseApi.remarkOf(talker) }.getOrDefault("")
        remarkCache[talker] = Cached(remark, now)
        return remark
    }

    /** 把 row 里字号最大的标题 TextView 改成群备注；只改显示，不动任何数据。 */
    private fun applyRemarkToRow(row: View, remark: String) {
        runCatching {
            val group = row as? ViewGroup ?: return
            val title = findTitleTextView(group) ?: return
            val current = title.text?.toString().orEmpty()
            if (current.isEmpty() || current == remark) return
            // 防御：标题不会太长，避免误改到摘要/时间等其它文本
            if (current.length > 40) return
            title.text = remark
        }.onFailure { WeLogger.d(TAG, "applyRemarkToRow failed: ${it.message}") }
    }

    /** 行内「最大字号且含字母」的 TextView 视为标题（与对话归拢的定位方式一致）。 */
    private fun findTitleTextView(root: ViewGroup): TextView? {
        var title: TextView? = null
        val queue = java.util.ArrayDeque<View>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v is TextView) {
                val t = v.text?.toString().orEmpty()
                if (t.isNotEmpty() && t.any { it.isLetter() } &&
                    (title == null || v.textSize > title.textSize)
                ) {
                    title = v
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) queue.addLast(v.getChildAt(i))
        }
        return title
    }
}
