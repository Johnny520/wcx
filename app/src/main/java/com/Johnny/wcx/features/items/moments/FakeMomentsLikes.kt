package com.Johnny.wcx.features.items.moments

import android.content.ContentValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tencent.mm.plugin.sns.ui.SnsCommentFooter
import com.tencent.mm.protocal.protobuf.SnsObject
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.createInstance
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.ui.WeMomentsApi
import com.Johnny.wcx.features.api.ui.WeMomentsContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.StarIcon
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.LinkedList

@Feature(name = "伪集赞", categories = ["朋友圈"], description = "自定义朋友圈点赞用户列表")
object FakeMomentsLikes : SwitchFeature(), WeMomentsContextMenuApi.IMenuItemsProvider,
    WeDatabaseListenerApi.IUpdateListener {

    private const val TAG = "FakeMomentsLikes"

    // 存储每个朋友圈动态的伪点赞用户配置 (snsId -> Set<WxId>)
    private val fakeLikeWxIds = mutableMapOf<Long, Set<String>>()
    private lateinit var parseFromMethod: Method
    private lateinit var snsUserProtobufClass: Class<*>
    private lateinit var snsUserProtobufClassWxIdField: Field

    override fun onEnable() {
        snsUserProtobufClass = SnsCommentFooter::class.java.getMethod("getCommentInfo").returnType
        snsUserProtobufClassWxIdField = snsUserProtobufClass.reflekt().firstField { type = String::class }.self
        parseFromMethod = SnsObject::class.reflekt().firstMethod { name = "parseFrom"; superclass() }.self
        WeMomentsContextMenuApi.addProvider(this)
        WeDatabaseListenerApi.addListener(this)
    }

    override fun onDisable() {
        WeMomentsContextMenuApi.removeProvider(this)
        WeDatabaseListenerApi.removeListener(this)
    }

    override fun getMenuItems(): List<WeMomentsContextMenuApi.MenuItem> {
        return listOf(
            WeMomentsContextMenuApi.MenuItem(
                777006,
                "伪点赞/清除伪点赞",
                StarIcon,
                { _, _ -> true }
            ) { moment ->
                val snsInfo = moment.snsInfo
                if (snsInfo == null) {
                    showToast("读取朋友圈信息失败，请重试")
                    return@MenuItem
                }
                val snsId = snsInfo.reflekt().getField("field_snsId", true) as? Long
                if (snsId == null) {
                    showToast("读取朋友圈 ID 失败")
                    return@MenuItem
                }
                if (!fakeLikeWxIds[snsId].isNullOrEmpty()) {
                    clearFakeLikes(snsId)
                    return@MenuItem
                }
                val contacts = WeDatabaseApi.getContacts()
                val currentSelected = emptySet<String>()

                showComposeDialog(moment.activity) {
                    var countInput by remember { mutableStateOf("") }

                    AlertDialogContent(
                        title = { Text("伪点赞方式") },
                        text = {
                            DefaultColumn {
                                Button(
                                    onClick = {
                                        onDismiss()
                                        showComposeDialog(moment.activity) {
                                            ContactsSelector(
                                                title = "选择伪点赞用户",
                                                contacts = contacts,
                                                initialSelectedWxIds = currentSelected,
                                                onDismiss = onDismiss,
                                                onConfirm = { selectedWxids ->
                                                    applyFakeLikes(snsId, selectedWxids.toSet())
                                                    onDismiss()
                                                }
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("选择指定联系人") }

                                HorizontalDivider()

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    OutlinedTextField(
                                        value = countInput,
                                        onValueChange = { countInput = it.filter(Char::isDigit) },
                                        label = { Text("随机数量") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Button(onClick = {
                                        val count = countInput.toIntOrNull() ?: 0
                                        if (count < 0) {
                                            showToast("请输入有效数量!")
                                            return@Button
                                        }
                                        val selected = if (count <= 0) emptySet()
                                        else contacts.shuffled().take(count).map { it.wxId }.toSet()
                                        applyFakeLikes(snsId, selected)
                                        onDismiss()
                                    }) { Text("确定") }
                                }
                            }
                        },
                        dismissButton = {
                            TextButton({
                                applyFakeLikes(snsId, emptySet())
                                onDismiss()
                            }) { Text("清除") }
                        },
                        confirmButton = { TextButton(onDismiss) { Text("取消") } }
                    )
                }
            }
        )
    }

    private fun readSnsId(moment: WeMomentsContextMenuApi.MomentsContext): Long? =
        runCatching { moment.snsInfo?.reflekt()?.getField("field_snsId", true) as? Long }.getOrNull()

    /** 清除某条朋友圈的伪点赞：从内存配置和 attrBuf 里同时移除，并刷新列表。 */
    private fun clearFakeLikes(snsId: Long) {
        val old = fakeLikeWxIds.remove(snsId) ?: return
        var updatedObj: SnsObject? = null
        val ok = WeMomentsApi.rewriteSnsInfoAttrBuf(snsId) { obj ->
            updatedObj = obj
            @Suppress("UNCHECKED_CAST")
            val list = obj.LikeUserList as? MutableList<Any>
            if (list != null) {
                list.removeAll { item ->
                    runCatching { snsUserProtobufClassWxIdField.get(item) as? String }.getOrNull() in old
                }
                obj.LikeUserList = LinkedList(list)
                obj.LikeUserListCount = list.size
                obj.LikeCount = list.size
                if (list.isEmpty()) obj.LikeFlag = 0
            }
        }
        FakeMomentsComments.refreshMomentsLists(snsId, updatedObj)
        showToast(if (ok) "已清除伪点赞" else "已清除配置，刷新朋友圈后生效")
        WeLogger.i(TAG, "已清除伪点赞 snsId=$snsId count=${old.size} rewriteOk=$ok")
    }

    override fun onUpdate(table: String, values: ContentValues, whereClause: String?, whereArgs: Array<String>?, conflictAlgorithm: Int) {
        try {
            injectFakeLikes(table, values)
        } catch (e: Throwable) {
            WeLogger.e(TAG, "failed to handle database update", e)
        }
    }

    /** 立即落库并刷新详情页内存，无需下滑刷新。 */
    private fun applyFakeLikes(snsId: Long, wxIds: Set<String>) {
        if (wxIds.isEmpty()) {
            fakeLikeWxIds.remove(snsId)
            showToast("已清除伪点赞配置")
        } else {
            fakeLikeWxIds[snsId] = wxIds
            showToast("已设置 ${wxIds.size} 个伪点赞")
        }
        var updatedObj: SnsObject? = null
        val ok = WeMomentsApi.rewriteSnsInfoAttrBuf(snsId) { obj ->
            @Suppress("UNCHECKED_CAST")
            val list = obj.LikeUserList as? MutableList<Any> ?: LinkedList()
            val removed = fakeLikeWxIds[snsId] ?: emptySet()
            list.removeAll { item ->
                runCatching { snsUserProtobufClassWxIdField.get(item) as? String }.getOrNull() in removed
            }
            val fake = LinkedList<Any>().apply {
                wxIds.forEach { wxid ->
                    snsUserProtobufClass.createInstance().apply {
                        snsUserProtobufClassWxIdField.set(this, wxid)
                        add(this)
                    }
                }
            }
            list.addAll(fake)
            obj.LikeUserList = LinkedList(list)
            obj.LikeUserListCount = list.size
            obj.LikeCount = list.size
            obj.LikeFlag = if (list.isEmpty()) 0 else 1
            updatedObj = obj
        }
        FakeMomentsComments.refreshMomentsLists(snsId, updatedObj)
        if (!ok) WeLogger.w(TAG, "伪点赞即时落库失败 snsId=$snsId（配置已保存，写库时补回）")
    }

    private fun injectFakeLikes(tableName: String, values: ContentValues) = runCatching {
        if (tableName != "SnsInfo") return@runCatching
        val snsId = values.get("snsId") as? Long ?: return@runCatching
        val fakeWxIds = fakeLikeWxIds[snsId] ?: emptySet()
        if (fakeWxIds.isEmpty()) return@runCatching

        val snsObj = SnsObject()
        parseFromMethod.invoke(snsObj, values.get("attrBuf") as? ByteArray ?: return@runCatching)

        val fakeList = LinkedList<Any>().apply {
            fakeWxIds.forEach { wxid ->
                snsUserProtobufClass.createInstance().apply {
                    snsUserProtobufClassWxIdField.set(this, wxid)
                    add(this)
                }
            }
        }

        snsObj.LikeUserList = fakeList
        snsObj.LikeUserListCount = fakeList.size
        snsObj.LikeCount = fakeList.size
        snsObj.LikeFlag = 1

        values.put("attrBuf", snsObj.toByteArray())
        WeLogger.i(TAG, "成功为朋友圈 $snsId 注入 ${fakeList.size} 个伪点赞")
    }.onFailure { WeLogger.e(TAG, "注入伪点赞失败", it) }
}
