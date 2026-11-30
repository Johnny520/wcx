package com.Johnny.wcx.features.items.moments

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.tencent.mm.protocal.protobuf.SnsObject
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.ui.WeMomentsApi
import com.Johnny.wcx.features.api.ui.WeMomentsContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.StarIcon
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.reflection.ClassLoaders
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * 伪评论：给某条朋友圈加一条「只有自己能看到」的评论。
 *
 * 实现不碰服务端 —— 直接改本地 attrBuf 里的 SnsObject（CommentUserList），
 * 再走 SnsInfoStorage.update 落库，然后通知朋友圈列表刷新。
 */
@Feature(
    name = "伪评论",
    categories = ["朋友圈"],
    description = "给任意朋友圈添加一条仅自己可见的评论"
)
object FakeMomentsComments : SwitchFeature(), WeMomentsContextMenuApi.IMenuItemsProvider {

    private const val TAG = "FakeMomentsComments"
    private const val MENU_ID = 777007

    private const val SNS_COMMENT_INFO_CLASS = "com.tencent.mm.protocal.protobuf.SnsCommentInfo"

    override fun onEnable() {
        WeMomentsContextMenuApi.addProvider(this)
        WeLogger.i(TAG, "enabled")
    }

    override fun onDisable() {
        WeMomentsContextMenuApi.removeProvider(this)
    }

    override fun getMenuItems(): List<WeMomentsContextMenuApi.MenuItem> = listOf(
        WeMomentsContextMenuApi.MenuItem(
            MENU_ID,
            "伪评论",
            StarIcon,
            { context, _ -> context.snsInfo != null }
        ) { moment ->
            val snsInfo = moment.snsInfo ?: return@MenuItem
            val snsId = runCatching {
                snsInfo.reflekt().getField("field_snsId", true) as? Long
            }.getOrNull() ?: run {
                showToast("拿不到这条朋友圈的 id")
                return@MenuItem
            }

            showComposeDialog(moment.activity) {
                var contentInput by remember { mutableStateOf("") }

                AlertDialogContent(
                    title = { Text("伪评论（仅自己可见）") },
                    text = {
                        DefaultColumn {
                            Text("用你自己的账号，在这条朋友圈下面加一条评论")
                            OutlinedTextField(
                                value = contentInput,
                                onValueChange = { contentInput = it },
                                label = { Text("评论内容") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    },
                    confirmButton = {
                        Button(onClick = {
                            val content = contentInput.trim()
                            if (content.isEmpty()) {
                                showToast("请输入评论内容")
                                return@Button
                            }
                            val me = currentWxId()
                            if (me.isEmpty()) {
                                showToast("取不到当前登录账号")
                                return@Button
                            }
                            val ok = WeMomentsApi.rewriteSnsInfoAttrBuf(snsId) { obj ->
                                appendFakeComment(obj, me, content)
                            }
                            if (ok) {
                                refreshMomentsLists()
                                showToast("已添加伪评论")
                                onDismiss()
                            } else {
                                showToast("添加失败，详见 WCX 日志")
                            }
                        }) { Text("确定") }
                    },
                    dismissButton = {
                        TextButton({ onDismiss() }) { Text("取消") }
                    }
                )
            }
        }
    )

    /** 把一条假评论塞进 SnsObject.CommentUserList。 */
    private fun appendFakeComment(obj: SnsObject, wxId: String, content: String) {
        val commentCls = runCatching {
            Class.forName(SNS_COMMENT_INFO_CLASS, false, ClassLoaders.HOST)
        }.getOrNull() ?: run {
            WeLogger.w(TAG, "$SNS_COMMENT_INFO_CLASS 不存在，无法构造伪评论")
            return
        }
        val item = runCatching {
            commentCls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        }.getOrNull() ?: run {
            WeLogger.w(TAG, "构造 SnsCommentInfo 失败")
            return
        }

        setStringField(item, listOf("username", "userName", "user_name"), wxId)
        setStringField(item, listOf("content", "Content"), content)
        setLongField(item, listOf("createTime", "create_time", "CreateTime"), System.currentTimeMillis() / 1000L)
        setStringField(item, listOf("nickname", "nickName"), "")

        // SnsCommentInfo 不在编译期 classpath（SnsObject 的泛型是 raw 类型），
        // 所以 CommentUserList / count 全部按字段名反射读写，不写死类型。
        runCatching {
            val cls = obj.javaClass
            val listField = cls.getField("CommentUserList")
            @Suppress("UNCHECKED_CAST")
            val list: MutableList<Any> =
                runCatching { listField.get(obj) as? MutableList<Any> }.getOrNull()
                    ?: java.util.LinkedList()
            list.add(item)
            listField.set(obj, list)
            runCatching { cls.getField("CommentUserListCount").set(obj, list.size) }
            runCatching { cls.getField("CommentCount").set(obj, list.size) }
        }.onFailure { WeLogger.e(TAG, "写入 CommentUserList 失败", it) }
    }

    private fun setStringField(target: Any, names: List<String>, value: String) {
        val f = findField(target.javaClass, names, String::class.java) ?: return
        runCatching { f.set(target, value) }
    }

    private fun setLongField(target: Any, names: List<String>, value: Long) {
        val f = findField(target.javaClass, names, Long::class.javaPrimitiveType) ?: return
        runCatching { f.setLong(target, value) }
    }

    private fun findField(clazz: Class<*>, names: List<String>, type: Class<*>?): Field? {
        val all = generateSequence<Class<*>>(clazz) { it.superclass }
            .takeWhile { it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .onEach { it.isAccessible = true }
            .filter { type == null || it.type == type }
            .toList()
        names.forEach { n ->
            all.firstOrNull { it.name.equals(n, ignoreCase = true) }?.let { return it }
        }
        return all.firstOrNull()
    }

    /** 当前登录账号（userinfo 表只有一行）。 */
    private fun currentWxId(): String = runCatching {
        if (!WeDatabaseApi.isReady) return ""
        WeDatabaseApi.rawQuery("SELECT username FROM userinfo LIMIT 1", arrayOf<Any>()).use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }
    }.getOrDefault("")

    /**
     * 改库后朋友圈列表不会自己刷新（微信只在收到服务端回包时重建列表）。
     * 这里遍历所有存活 Activity，对朋友圈相关页调一次 notifyDataSetChanged。
     */
    private fun refreshMomentsLists() {
        runCatching {
            val atCls = Class.forName("android.app.ActivityThread")
            val current = atCls.getMethod("currentActivityThread").invoke(null) ?: return
            val field = atCls.getDeclaredField("mActivities").apply { isAccessible = true }
            val map = field.get(current) as? Map<*, *> ?: return
            map.values.forEach { record ->
                val activity = runCatching {
                    record!!.javaClass.getField("activity").get(record) as? android.app.Activity
                }.getOrNull() ?: return@forEach
                if (!activity.javaClass.name.startsWith("com.tencent.mm.plugin.sns")) return@forEach
                invokeNoArg(activity, "notifyDataSetChanged")
                refreshRecyclerIn(activity.window?.decorView)
            }
        }.onFailure { WeLogger.w(TAG, "refreshMomentsLists failed: ${it.message}") }
    }

    private fun refreshRecyclerIn(view: android.view.View?) {
        if (view == null) return
        if (view is androidx.recyclerview.widget.RecyclerView) {
            runCatching { view.adapter?.notifyDataSetChanged() }
            return
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) refreshRecyclerIn(view.getChildAt(i))
        }
    }

    private fun invokeNoArg(target: Any, name: String) {
        val m: Method = runCatching { target.javaClass.getMethod(name) }.getOrNull() ?: return
        runCatching { m.invoke(target) }
    }
}
