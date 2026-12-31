package com.Johnny.wcx.features.items.moments

import android.app.Activity
import android.content.ContentValues
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tencent.mm.protocal.protobuf.SnsObject
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeDatabaseListenerApi
import com.Johnny.wcx.features.api.ui.WeMomentsApi
import com.Johnny.wcx.features.api.ui.WeMomentsContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.StarIcon
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.reflection.ClassLoaders
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.LinkedList

/**
 * 伪评论：给朋友圈加若干条仅本机可见的评论。
 *
 * 交互：长按朋友圈 → 选好友（可多选）→ 统一内容 / 每人不同 / 每人随机 → 已有伪评论时菜单显示「清除伪评论」。
 * 持久化：配置存本地（WePrefs JSON）；微信每次把 SnsObject 重新序列化写回 attrBuf 前，
 * 通过 [WeDatabaseListenerApi.IUpdateListener] 把伪评论补回去，因此刷新/重新拉取都不会丢。
 */
@Feature(
    name = "伪评论",
    categories = ["朋友圈"],
    description = "给任意朋友圈添加仅自己可见的评论（可选好友、模板，可持久保留）"
)
object FakeMomentsComments : SwitchFeature(), WeMomentsContextMenuApi.IMenuItemsProvider,
    WeDatabaseListenerApi.IUpdateListener {

    private const val TAG = "FakeMomentsComments"
    private const val MENU_ID = 777007
    private const val PREFS_DATA = "fake_moments_comments_v1"
    private const val PREFS_TEMPLATES = "fake_moments_comment_templates_v1"
    private val SNS_COMMENT_INFO_CLASSES = listOf(
        "com.tencent.mm.protocal.protobuf.SnsCommentInfo",
        "ci5.dk6" // 8.0.81 混淆后的候选评论项类
    )
    private const val MAX_VISIBLE_TEMPLATES = 6

    // 8.0.81 中评论项类混淆为 ci5.dk6，字段名全混淆；
    // 离线 DEX 交叉引用已确认 d=username、h=content（SnsCommentFooter.getCommentInfo 的返回类型
    // 即该类，且第一个 String 字段 d 已被伪点赞实机验证；h 紧邻 comment_content 写入）。
    private const val OBSCURED_COMMENT_CLASS = "ci5.dk6"
    private val USERNAME_FIELDS = listOf("username", "userName", "user_name", "d")
    private val CONTENT_FIELDS = listOf("content", "Content", "h")
    private var realSampleLogged = false
    @Volatile private var detectedTimeField: String? = null
    private const val MIN_REASONABLE_TIME = 946684800L // 2000-01-01 UTC，秒

    /** 一条伪评论配置。 */
    private data class FakeComment(
        val wxId: String,
        val name: String,
        val content: String,
        val createTime: Int
    )

    /** snsId -> 该条朋友圈的伪评论列表。 */
    private val configs = mutableMapOf<Long, MutableList<FakeComment>>()

    private var commentCls: Class<*>? = null
    private var parseFromMethod: Method? = null

    override fun onEnable() {
        // 两条初始化彼此独立：评论项类缺失不应连累 SnsObject.parseFrom 的解析
        runCatching {
            parseFromMethod = SnsObject::class.reflekt().firstMethod { name = "parseFrom"; superclass() }.self
        }.onFailure {
            WeLogger.w(TAG, "SnsObject.parseFrom 不可用，写库补回伪评论将跳过", it)
        }
        commentCls = SNS_COMMENT_INFO_CLASSES.firstNotNullOfOrNull { name ->
            runCatching { Class.forName(name, false, ClassLoaders.HOST) }.getOrNull()
        }
        if (commentCls == null) {
            WeLogger.w(TAG, "当前微信版本未找到朋友圈评论项类，伪评论功能暂不可用（不影响其它功能）")
        }
        realSampleLogged = false
        detectedTimeField = null
        loadConfigs()
        WeMomentsContextMenuApi.addProvider(this)
        WeDatabaseListenerApi.addListener(this)
        WeLogger.i(TAG, "enabled, 已加载 ${configs.size} 条朋友圈的伪评论配置")
    }

    override fun onDisable() {
        WeMomentsContextMenuApi.removeProvider(this)
        WeDatabaseListenerApi.removeListener(this)
    }

    // ── 长按菜单 ────────────────────────────────────────────────

    override fun getMenuItems(): List<WeMomentsContextMenuApi.MenuItem> = listOf(
        WeMomentsContextMenuApi.MenuItem(
            MENU_ID,
            "伪评论/清除伪评论",
            StarIcon,
            { _, _ -> true }
        ) { moment ->
            val snsId = readSnsId(moment)
            if (snsId != null && !configs[snsId].isNullOrEmpty()) {
                clearFakeComments(snsId)
                return@MenuItem
            }
            val snsInfo = moment.snsInfo
            if (snsInfo == null) {
                showToast("读取朋友圈信息失败，请重试")
                return@MenuItem
            }
            if (snsId == null) {
                showToast("读取朋友圈 ID 失败")
                return@MenuItem
            }
            val activity = moment.activity
            val contacts = runCatching { WeDatabaseApi.getContacts() }.getOrDefault(emptyList())
            if (contacts.isEmpty()) {
                showToast("联系人列表还没就绪，请稍后重试")
                return@MenuItem
            }
            val existing = configs[snsId].orEmpty()

            showComposeDialog(activity) {
                ContactsSelector(
                    title = "选择评论好友（可多选）",
                    contacts = contacts,
                    initialSelectedWxIds = existing.map { it.wxId }.toSet(),
                    fullScreen = true,
                    onDismiss = onDismiss,
                    onConfirm = { selected ->
                        onDismiss()
                        if (selected.isEmpty()) {
                            showToast("未选择好友")
                        } else {
                            val names = LinkedHashMap<String, String>()
                            selected.forEach { wxId ->
                                names[wxId] = contacts.firstOrNull { it.wxId == wxId }?.displayName?.takeIf { it.isNotBlank() } ?: wxId
                            }
                            if (existing.isEmpty()) {
                                showContentEditor(activity, snsId, existing, names, clearFirst = false)
                            } else {
                                askClearFirst(activity, snsId, existing, names)
                            }
                        }
                    }
                )
            }
        }
    )

    private fun readSnsId(moment: WeMomentsContextMenuApi.MomentsContext): Long? =
        runCatching { moment.snsInfo?.reflekt()?.getField("field_snsId", true) as? Long }.getOrNull()

    /** 清除某条朋友圈的伪评论：内存配置 + attrBuf + 刷新列表。 */
    private fun clearFakeComments(snsId: Long) {
        val old = configs.remove(snsId) ?: return
        saveConfigs()
        var updatedObj: SnsObject? = null
        val ok = WeMomentsApi.rewriteSnsInfoAttrBuf(snsId) { obj ->
            updatedObj = obj
            val listField = runCatching { obj.javaClass.getField("CommentUserList") }.getOrNull()
            @Suppress("UNCHECKED_CAST")
            val list = listField?.get(obj) as? MutableList<Any>
            if (list != null) {
                list.removeAll { item -> old.any { matchComment(item, it) } }
                listField.set(obj, list)
                runCatching { obj.javaClass.getField("CommentUserListCount").set(obj, list.size) }
                runCatching { obj.javaClass.getField("CommentCount").set(obj, list.size) }
            }
        }
        refreshMomentsLists(snsId, updatedObj)
        showToast(if (ok) "已清除伪评论" else "已清除配置，刷新朋友圈后生效")
        WeLogger.i(TAG, "已清除伪评论 snsId=$snsId count=${old.size} rewriteOk=$ok")
    }

    /** 已有伪评论时先问是否清空。 */
    private fun askClearFirst(
        activity: Activity,
        snsId: Long,
        existing: List<FakeComment>,
        names: LinkedHashMap<String, String>
    ) {
        showComposeDialog(activity) {
            AlertDialogContent(
                title = { Text("已有伪评论") },
                text = {
                    DefaultColumn {
                        Text("这条朋友圈已有 ${existing.size} 条伪评论：")
                        existing.take(5).forEach { Text("· ${it.name}：${it.content}", fontSize = 13.sp) }
                        if (existing.size > 5) Text("… 共 ${existing.size} 条", fontSize = 13.sp)
                        Text("添加前要清空已有的吗？", fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                        TextButton({ onDismiss() }) { Text("取消") }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        onDismiss()
                        showContentEditor(activity, snsId, existing, names, clearFirst = true)
                    }) { Text("清空后添加") }
                },
                dismissButton = {
                    TextButton({
                        onDismiss()
                        showContentEditor(activity, snsId, existing, names, clearFirst = false)
                    }) { Text("保留并追加") }
                }
            )
        }
    }

    /** 内容编辑框：统一内容 / 每人不同 / 每人随机。 */
    private fun showContentEditor(
        activity: Activity,
        snsId: Long,
        existing: List<FakeComment>,
        names: LinkedHashMap<String, String>,
        clearFirst: Boolean
    ) {
        val initialTemplates = loadTemplates()
        showComposeDialog(activity) {
            var mode by remember { mutableStateOf(0) } // 0 统一 / 1 每人不同 / 2 每人随机
            var content by remember { mutableStateOf("") }
            var templateInput by remember { mutableStateOf("") }
            var templates by remember { mutableStateOf(initialTemplates) }
            val perText = remember { mutableStateMapOf<String, String>() }

            AlertDialogContent(
                title = { Text(if (names.size > 1) "伪评论（${names.size} 人）" else "伪评论") },
                text = {
                    DefaultColumn {
                        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "统一内容", 1 to "每人不同", 2 to "每人随机").forEach { (value, label) ->
                                val selected = mode == value
                                Text(
                                    label,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .clickable { mode = value }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    color = if (selected) androidx.compose.material3.MaterialTheme.colorScheme.primary
                                    else androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        HorizontalDivider()

                        when (mode) {
                            0 -> {
                                Text(
                                    if (names.size > 1) "所有人使用同一条评论内容"
                                    else "以下内容会作为好友 ${names.values.firstOrNull().orEmpty()} 的评论显示",
                                    fontSize = 12.sp
                                )
                                OutlinedTextField(
                                    value = content,
                                    onValueChange = { content = it },
                                    label = { Text("评论内容") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (templates.isNotEmpty()) {
                                    Text("模板（点一下填入）", fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                                    templates.take(MAX_VISIBLE_TEMPLATES).forEach { t ->
                                        Text(
                                            "· $t",
                                            fontSize = 14.sp,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { content = t }
                                                .padding(vertical = 6.dp)
                                        )
                                    }
                                    Button(onClick = { content = templates.random() }) { Text("随机模板") }
                                }
                                HorizontalDivider()
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    OutlinedTextField(
                                        value = templateInput,
                                        onValueChange = { templateInput = it },
                                        label = { Text("新增模板") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Button(onClick = {
                                        val t = templateInput.trim()
                                        when {
                                            t.isEmpty() -> showToast("模板不能为空")
                                            templates.contains(t) -> showToast("模板已存在")
                                            else -> {
                                                templates = templates + t
                                                saveTemplates(templates)
                                                templateInput = ""
                                                showToast("已保存模板")
                                            }
                                        }
                                    }) { Text("存为模板") }
                                }
                            }
                            1 -> {
                                Text("为每位好友分别填写不同内容（留空的跳过）", fontSize = 12.sp)
                                names.forEach { (wxId, name) ->
                                    OutlinedTextField(
                                        value = perText[wxId].orEmpty(),
                                        onValueChange = { perText[wxId] = it },
                                        label = { Text(name) },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                            2 -> {
                                Text("每位好友从下面模板中随机获得一条不同内容", fontSize = 12.sp)
                                if (templates.isEmpty()) {
                                    Text("还没有模板，请先在「统一内容」里添加", fontSize = 13.sp)
                                } else {
                                    templates.take(MAX_VISIBLE_TEMPLATES).forEach { t ->
                                        Text("· $t", fontSize = 14.sp, modifier = Modifier.padding(vertical = 4.dp))
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val contents = when (mode) {
                            0 -> {
                                val text = content.trim()
                                if (text.isEmpty()) {
                                    showToast("请输入评论内容")
                                    return@Button
                                }
                                names.keys.associateWith { text }
                            }
                            1 -> names.keys.mapNotNull { wxId ->
                                perText[wxId]?.trim()?.takeIf { it.isNotEmpty() }?.let { wxId to it }
                            }.toMap().also {
                                if (it.isEmpty()) {
                                    showToast("请至少填写一条评论内容")
                                    return@Button
                                }
                            }
                            else -> {
                                if (templates.isEmpty()) {
                                    showToast("请先添加模板")
                                    return@Button
                                }
                                val pool = mutableListOf<String>()
                                names.keys.associateWith {
                                    if (pool.isEmpty()) pool.addAll(templates.shuffled())
                                    pool.removeAt(0)
                                }
                            }
                        }
                        onDismiss()
                        applyComments(activity, snsId, existing, names, contents, clearFirst)
                    }) { Text("添加") }
                },
                dismissButton = {
                    TextButton({ onDismiss() }) { Text("取消") }
                }
            )
        }
    }

    /** 写入配置 → 立即落库 → 刷新列表。 */
    private fun applyComments(
        activity: Activity,
        snsId: Long,
        existing: List<FakeComment>,
        names: LinkedHashMap<String, String>,
        contents: Map<String, String>,
        clearFirst: Boolean
    ) {
        val list = if (clearFirst) mutableListOf() else existing.toMutableList()
        val before = list.size
        val now = (System.currentTimeMillis() / 1000L).toInt()
        contents.forEach { (wxId, text) ->
            if (list.none { it.wxId == wxId && it.content == text }) {
                list.add(FakeComment(wxId, names[wxId] ?: wxId, text, now))
            }
        }
        if (list.size == before) {
            showToast("没有可添加的伪评论")
            return
        }
        configs[snsId] = list
        saveConfigs()

        var updatedObj: SnsObject? = null
        val ok = WeMomentsApi.rewriteSnsInfoAttrBuf(snsId) { obj ->
            val publishTime = readPublishTime(obj, snsId)
            val nowSec = System.currentTimeMillis() / 1000L
            val refreshed = list.map { it.copy(createTime = randomCommentTime(publishTime, nowSec)) }.toMutableList()
            configs[snsId] = refreshed
            saveConfigs()
            injectComments(obj, refreshed)
            updatedObj = obj
        }
        refreshMomentsLists(snsId, updatedObj)
        val added = list.size - before
        if (ok) {
            showToast("已添加 $added 条伪评论")
            WeLogger.i(TAG, "已添加伪评论 snsId=$snsId added=$added total=${list.size} clearFirst=$clearFirst")
        } else {
            showToast("配置已保存，刷新朋友圈后生效")
            WeLogger.w(TAG, "即时落库失败，配置已保存 snsId=$snsId")
        }
    }

    // ── 持久化：微信重写 attrBuf 前补回 ───────────────────────

    override fun onUpdate(
        table: String,
        values: ContentValues,
        whereClause: String?,
        whereArgs: Array<String>?,
        conflictAlgorithm: Int
    ) {
        try {
            injectOnWrite(table, values)
        } catch (e: Throwable) {
            WeLogger.e(TAG, "failed to handle database update", e)
        }
    }

    private fun injectOnWrite(tableName: String, values: ContentValues) = runCatching {
        if (tableName != "SnsInfo") return@runCatching
        // 尚未采到真机评论样本时，借 SnsInfo 写库做一次只读探测（采到后零开销）
        if (!realSampleLogged) {
            val buf0 = values.get("attrBuf") as? ByteArray
            val m0 = parseFromMethod
            if (buf0 != null && m0 != null) {
                runCatching {
                    val probe = SnsObject()
                    m0.invoke(probe, buf0)
                    inspectRealComments(probe)
                }
            }
        }
        val snsId = values.get("snsId") as? Long ?: return@runCatching
        val list = configs[snsId] ?: return@runCatching
        if (list.isEmpty()) return@runCatching
        val buf = values.get("attrBuf") as? ByteArray ?: return@runCatching
        val method = parseFromMethod ?: return@runCatching

        val snsObj = SnsObject()
        method.invoke(snsObj, buf)
        val publishTime = readPublishTime(snsObj, snsId)
        val nowSec = System.currentTimeMillis() / 1000L
        val refreshed = list.map { fc ->
            if (publishTime > 0 && fc.createTime in publishTime..nowSec) fc
            else fc.copy(createTime = randomCommentTime(publishTime, nowSec))
        }.toMutableList()
        configs[snsId] = refreshed
        injectComments(snsObj, refreshed)
        values.put("attrBuf", snsObj.toByteArray())
        WeLogger.d(TAG, "写库前补回 ${list.size} 条伪评论 snsId=$snsId")
    }

    /** 把伪评论写进 SnsObject.CommentUserList（先移除同人同内容的旧项，保证幂等）。 */
    private fun injectComments(obj: SnsObject, list: List<FakeComment>) {
        val cls = obj.javaClass
        val listField = runCatching { cls.getField("CommentUserList") }.getOrNull() ?: run {
            WeLogger.w(TAG, "SnsObject 没有 CommentUserList 字段")
            return
        }
        @Suppress("UNCHECKED_CAST")
        val target: MutableList<Any> =
            runCatching { listField.get(obj) as? MutableList<Any> }.getOrNull() ?: LinkedList()

        // 幂等：同一个人 + 同内容的伪评论已存在就不再追加
        list.forEach { fc ->
            val duplicated = target.any { item -> matchComment(item, fc) }
            if (!duplicated) {
                newCommentItem(fc)?.let { target.add(it) }
            }
        }
        runCatching { listField.set(obj, target) }
        runCatching { cls.getField("CommentUserListCount").set(obj, target.size) }
        runCatching { cls.getField("CommentCount").set(obj, target.size) }
    }

    private fun matchComment(item: Any, fc: FakeComment): Boolean {
        val user = readString(item, USERNAME_FIELDS) ?: return false
        if (user != fc.wxId) return false
        val text = readString(item, CONTENT_FIELDS) ?: return false
        return text == fc.content
    }

    private fun newCommentItem(fc: FakeComment): Any? {
        val clazz = commentCls ?: return null
        val item = runCatching {
            clazz.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        }.getOrNull() ?: run {
            WeLogger.w(TAG, "构造 SnsCommentInfo 失败")
            return null
        }
        val userOk = setStringField(item, USERNAME_FIELDS, fc.wxId)
        val contentOk = setStringField(item, CONTENT_FIELDS, fc.content)
        if (!userOk || !contentOk) {
            WeLogger.w(TAG, "评论项字段结构已变更，跳过写入伪评论以避免写入空对象")
            return null
        }
        val timeNames = buildList {
            add("createTime")
            add("create_time")
            add("CreateTime")
            detectedTimeField?.let { add(it) }
            // 8.0.81 评论项混淆为 ci5.dk6：DEX 交叉引用确认 jj6.m(秒级时间) -> dk6.i
            add("i")
        }
        val timeOk = setNumericField(item, timeNames, fc.createTime.toLong())
        if (!timeOk) {
            WeLogger.w(TAG, "评论项时间字段未识别[${item.javaClass.name}]，伪评论时间将显示 1970；请在该条朋友圈真实评论一次后重试")
        }
        if (commentCls?.name != OBSCURED_COMMENT_CLASS) {
            setStringField(item, listOf("nickname", "nickName"), fc.name)
            setIntField(item, listOf("commentId", "comment_id"), (System.nanoTime() and 0x7FFFFFFF).toInt())
        }
        return item
    }

    /**
     * 真机评论字段取证：微信写库时若 CommentUserList 里有真实评论，打印一条字段样本，
     * 便于后续微信混淆改名时精确对齐 username/content/nickname/createTime 字段。
     * 只打一次，不改动数据，也不打印完整正文。
     */
    private fun inspectRealComments(obj: SnsObject) {
        if (realSampleLogged) return
        val listField = runCatching { obj.javaClass.getField("CommentUserList") }.getOrNull() ?: return
        val first = (runCatching { listField.get(obj) as? List<*> }.getOrNull() ?: return).firstOrNull() ?: return
        realSampleLogged = true
        val sample = first.javaClass.declaredFields.joinToString(", ") { f ->
            runCatching {
                f.isAccessible = true
                val v = f.get(first)
                val text = when (v) {
                    is String -> v.take(40)
                    else -> v?.toString()?.take(24) ?: "null"
                }
                "${f.name}(${f.type.simpleName})=$text"
            }.getOrDefault("${f.name}=?")
        }
        WeLogger.i(TAG, "真实评论项字段样本[${first.javaClass.name}]: $sample")
        val nowSec = System.currentTimeMillis() / 1000L
        val timeField = first.javaClass.declaredFields.firstOrNull { f ->
            if (f.type != Int::class.javaPrimitiveType && f.type != Long::class.javaPrimitiveType) return@firstOrNull false
            runCatching {
                f.isAccessible = true
                val v = when (f.type) {
                    Int::class.javaPrimitiveType -> f.getInt(first).toLong()
                    else -> f.getLong(first)
                }
                v in MIN_REASONABLE_TIME..(nowSec + 86400L)
            }.getOrDefault(false)
        }
        if (timeField != null) {
            detectedTimeField = timeField.name
            WeLogger.i(TAG, "真实评论时间字段[${first.javaClass.name}]: ${timeField.name}(${timeField.type.simpleName})")
        }
    }

    /** 读取该条朋友圈发布时间（秒）：优先 SnsObject，其次 SnsInfo.getCreateTime()。 */
    private fun readPublishTime(obj: SnsObject, snsId: Long): Long {
        val fromObj = readSecondsField(obj, listOf("createTime", "create_time", "CreateTime"))
        if (fromObj in MIN_REASONABLE_TIME..(System.currentTimeMillis() / 1000L + 86400L)) return fromObj
        return runCatching {
            val info = WeMomentsApi.getSnsInfoBySnsId(snsId) ?: return@runCatching 0L
            (info.javaClass.methods.firstOrNull { it.name == "getCreateTime" && it.parameterCount == 0 }
                ?.invoke(info) as? Number)?.toLong() ?: 0L
        }.getOrDefault(0L)
    }

    private fun readSecondsField(target: Any, names: List<String>): Long {
        val f = findField(target.javaClass, names, null) ?: return 0L
        return runCatching { (f.get(target) as? Number)?.toLong() ?: 0L }.getOrDefault(0L)
    }

    /** 伪评论时间随机落在 [朋友圈发布时间, 当前真实时间] 闭区间内（秒级）。 */
    private fun randomCommentTime(publishTime: Long, nowSec: Long): Int {
        val safeNow = nowSec.coerceAtLeast(MIN_REASONABLE_TIME)
        val start = publishTime.takeIf { it in MIN_REASONABLE_TIME..safeNow } ?: safeNow
        if (start >= safeNow) return safeNow.toInt()
        return (start + kotlin.random.Random.nextLong(0, safeNow - start + 1)).toInt()
    }

    // ── 反射工具 ───────────────────────────────────────────────

    private fun readString(target: Any, names: List<String>): String? {
        val f = findField(target.javaClass, names, String::class.java) ?: return null
        return runCatching { f.get(target) as? String }.getOrNull()
    }

    private fun setStringField(target: Any, names: List<String>, value: String): Boolean {
        val f = findField(target.javaClass, names, String::class.java) ?: return false
        return runCatching { f.set(target, value); true }.getOrDefault(false)
    }

    private fun setLongField(target: Any, names: List<String>, value: Long) {
        val f = findField(target.javaClass, names, Long::class.javaPrimitiveType) ?: return
        runCatching { f.setLong(target, value) }
    }

    private fun setIntField(target: Any, names: List<String>, value: Int) {
        val f = findField(target.javaClass, names, Int::class.javaPrimitiveType) ?: return
        runCatching { f.setInt(target, value) }
    }

    private fun setNumericField(target: Any, names: List<String>, value: Long): Boolean {
        val f = findField(target.javaClass, names, null) ?: return false
        return runCatching {
            when (f.type) {
                Int::class.javaPrimitiveType -> f.setInt(target, value.toInt())
                Long::class.javaPrimitiveType -> f.setLong(target, value)
                Short::class.javaPrimitiveType -> f.setShort(target, value.toShort())
                else -> return false
            }
            true
        }.getOrDefault(false)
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
        // 不做同类型首字段兜底：微信 8.0.81 混淆后字段名变化，盲写会破坏数据
        return null
    }

    // ── 配置存取 ───────────────────────────────────────────────

    private fun loadConfigs() {
        configs.clear()
        runCatching {
            val raw = WePrefs.getStringOrDef(PREFS_DATA, "")
            if (raw.isBlank()) return
            val root = JSONObject(raw)
            root.keys().forEach { key ->
                val snsId = key.toLongOrNull() ?: return@forEach
                val arr = root.optJSONArray(key) ?: return@forEach
                val list = mutableListOf<FakeComment>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    list.add(
                        FakeComment(
                            o.optString("wxId"),
                            o.optString("name"),
                            o.optString("content"),
                            o.optInt("createTime")
                        )
                    )
                }
                if (list.isNotEmpty()) configs[snsId] = list
            }
        }.onFailure { WeLogger.w(TAG, "读取伪评论配置失败: ${it.message}") }
    }

    private fun saveConfigs() {
        runCatching {
            val root = JSONObject()
            configs.forEach { (snsId, list) ->
                val arr = JSONArray()
                list.forEach { fc ->
                    arr.put(
                        JSONObject()
                            .put("wxId", fc.wxId)
                            .put("name", fc.name)
                            .put("content", fc.content)
                            .put("createTime", fc.createTime)
                    )
                }
                root.put(snsId.toString(), arr)
            }
            WePrefs.putString(PREFS_DATA, root.toString())
        }.onFailure { WeLogger.w(TAG, "保存伪评论配置失败: ${it.message}") }
    }

    private fun loadTemplates(): List<String> = runCatching {
        val raw = WePrefs.getStringOrDef(PREFS_TEMPLATES, "")
        if (raw.isBlank()) emptyList()
        else {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        }
    }.getOrDefault(emptyList())

    private fun saveTemplates(list: List<String>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            WePrefs.putString(PREFS_TEMPLATES, arr.toString())
        }.onFailure { WeLogger.w(TAG, "保存模板失败: ${it.message}") }
    }

    // ── 列表刷新 ───────────────────────────────────────────────

    /**
     * 改库后朋友圈列表不会自己刷新（微信只在收到服务端回包时重建列表）。
     * 这里遍历所有存活 Activity，对朋友圈相关页调一次 notifyDataSetChanged。
     */
    internal fun refreshMomentsLists(snsId: Long? = null, updated: SnsObject? = null) {
        runCatching {
            val atCls = Class.forName("android.app.ActivityThread")
            val current = atCls.getMethod("currentActivityThread").invoke(null) ?: return
            val field = atCls.getDeclaredField("mActivities").apply { isAccessible = true }
            val map = field.get(current) as? Map<*, *> ?: return
            map.values.forEach { record ->
                val activity = runCatching {
                    record!!.javaClass.getField("activity").get(record) as? Activity
                }.getOrNull() ?: return@forEach
                if (!activity.javaClass.name.startsWith("com.tencent.mm.plugin.sns")) return@forEach
                val detailPage = activity.javaClass.name.contains("SnsCommentDetailUI")
                if (snsId != null && updated != null && (activityMatchesSnsId(activity, snsId) || detailPage)) {
                    syncCachedSnsObject(activity, updated)
                    refreshRecyclerIn(activity.window?.decorView, snsId, updated)
                } else {
                    refreshRecyclerIn(activity.window?.decorView)
                }
                invokeNoArg(activity, "notifyDataSetChanged")
            }
        }.onFailure { WeLogger.w(TAG, "refreshMomentsLists failed: ${it.message}") }
    }

    private fun activityMatchesSnsId(activity: Activity, snsId: Long): Boolean {
        val unsigned = java.lang.Long.toUnsignedString(snsId)
        var c: Class<*>? = activity.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                val v = runCatching { f.isAccessible = true; f.get(activity) }.getOrNull() ?: continue
                val matched = when (v) {
                    is Number -> v.toLong() == snsId
                    is String -> v == unsigned || v == snsId.toString()
                    else -> false
                }
                if (matched) return true
            }
            c = c.superclass
        }
        return false
    }

    /** 把数据库里的新 SnsObject 同步到详情页内存缓存，使评论/点赞即时可见。 */
    private fun syncCachedSnsObject(holder: Any, updated: SnsObject) {
        val copyFields = listOf(
            "CommentUserList", "CommentUserListCount", "CommentCount",
            "LikeUserList", "LikeUserListCount", "LikeCount", "LikeFlag"
        )
        val visited = java.util.IdentityHashMap<Any, Boolean>()
        val queue = ArrayDeque<Any>()
        queue.add(holder)
        var scanned = 0
        while (queue.isNotEmpty() && scanned < 600) {
            val obj = queue.removeFirst()
            if (visited.put(obj, true) != null) continue
            scanned++
            if (obj is SnsObject && obj !== updated) {
                copyFields.forEach { name ->
                    runCatching {
                        val src = findField(updated.javaClass, listOf(name), null) ?: return@runCatching
                        val dst = findField(obj.javaClass, listOf(name), null) ?: return@runCatching
                        dst.set(obj, src.get(updated))
                    }
                }
                continue
            }
            var c: Class<*>? = obj.javaClass
            while (c != null && c != Any::class.java) {
                for (f in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() ?: continue
                    if (v is MutableList<*> && commentCls != null && v.firstOrNull()?.javaClass == commentCls) {
                        // 详情页 CommentListAdapter.d 直接持有评论项列表，同步替换后 notifyDataSetChanged 即时生效
                        val refreshed = runCatching {
                            findField(updated.javaClass, listOf("CommentUserList"), null)?.get(updated) as? List<*>
                        }.getOrNull()
                        if (refreshed != null) {
                            @Suppress("UNCHECKED_CAST")
                            val target = v as MutableList<Any>
                            target.clear()
                            target.addAll(refreshed.filterNotNull())
                        }
                    }
                    if (v is SnsObject || v is androidx.recyclerview.widget.RecyclerView.Adapter<*> ||
                        v is android.widget.ListAdapter || v is List<*> || v is android.view.View
                    ) {
                        queue.add(v)
                    }
                }
                c = c.superclass
            }
        }
    }

    private fun refreshRecyclerIn(view: android.view.View?, snsId: Long? = null, updated: SnsObject? = null) {
        if (view == null) return
        if (view is androidx.recyclerview.widget.RecyclerView) {
            if (snsId != null && updated != null) view.adapter?.let { syncCachedSnsObject(it, updated) }
            runCatching { view.adapter?.notifyDataSetChanged() }
            return
        }
        if (view is android.widget.ListView) {
            if (snsId != null && updated != null) view.adapter?.let { syncCachedSnsObject(it, updated) }
            runCatching { (view.adapter as? android.widget.BaseAdapter)?.notifyDataSetChanged() }
            return
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) refreshRecyclerIn(view.getChildAt(i), snsId, updated)
        }
    }

    private fun invokeNoArg(target: Any, name: String) {
        val m: Method = runCatching { target.javaClass.getMethod(name) }.getOrNull() ?: return
        runCatching { m.invoke(target) }
    }
}
