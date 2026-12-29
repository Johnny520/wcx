package com.Johnny.wcx.features.items.chat

import android.annotation.SuppressLint
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import de.robv.android.xposed.XC_MethodHook
import dev.ujhhgtg.reflekt.reflekt
import com.Johnny.wcx.features.api.core.models.MessageInfo
import com.Johnny.wcx.features.api.ui.WeChatMessageViewApi
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.android.isDarkMode
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.formatEpoch


@Feature(name = "消息时间增强", categories = ["聊天"], description = "显示精确消息发送时间并允许显示更多详情")
object MessageTimeEnhancements : ClickableFeature(),
    WeChatMessageViewApi.ICreateViewListener {

    override fun onEnable() {
        WeChatMessageViewApi.addListener(this)
    }

    override fun onDisable() {
        WeChatMessageViewApi.removeListener(this)
    }

    private var timeFormat by prefOption("msg_time_pattern", "yyyy/MM/dd HH:mm:ss")
    private var textSize by prefOption("msg_time_text_size", 11)
    private var displayFormat by prefOption("msg_time_display_format", $$"$time | $type")
    private var isAlwaysCentered by prefOption("msg_time_always_centered", false)
    private var isAlwaysVisible by prefOption("msg_time_always_visible", false)
    private var textColorLight by prefOption("msg_time_color_light", "gray")
    private var textColorDark by prefOption("msg_time_color_dark", "gray")
    private var position by prefOption("msg_time_position", "above")

    private fun getFormattedText(msgInfo: MessageInfo): String {
        var result = displayFormat

        if (result.contains($$"$time")) {
            val timeStr = formatEpoch(msgInfo.createTime, timeFormat)
            result = result.replace($$"$time", timeStr)
        }

        if (result.contains($$"$relativeTime")) {
            val createTime = msgInfo.createTime
            val zoneId = java.time.ZoneId.systemDefault()
            val epochDay = java.time.LocalDate.now(zoneId).toEpochDay() -
                    java.time.Instant.ofEpochMilli(createTime).atZone(zoneId).toLocalDate().toEpochDay()
            val relTimeStr = when {
                epochDay > 1 -> "$epochDay 天前"
                epochDay == 1L -> "昨天"
                else -> {
                    val diff = System.currentTimeMillis() - createTime
                    when {
                        diff <= 0 -> "刚刚"
                        else -> {
                            val mins = diff / 60000
                            val hours = diff / 3600000
                            when {
                                mins < 1 -> "刚刚"
                                hours < 1 -> "$mins 分钟前"
                                else -> "${maxOf(hours, 1L)} 小时前"
                            }
                        }
                    }
                }
            }
            result = result.replace($$"$relativeTime", relTimeStr)
        }

        if (result.contains($$"$type")) {
//            val typeStr = "0x${msgInfo.typeCode.toString(16).uppercase(Locale.ROOT)}"
//            result = result.replace($$"$type", typeStr)
            result = result.replace($$"$type", msgInfo.typeCode.toString())
        }

        if (result.contains($$"$msgId")) {
            result = result.replace($$"$msgId", msgInfo.id.toString())
        }

        if (result.contains($$"$msgSvrId")) {
            result = result.replace($$"$msgSvrId", msgInfo.serverId.toString())
        }

        if (result.contains($$"$mentionedUsers")) {
            val atStr = when {
                msgInfo.mentionedUsers.isEmpty() -> ""
                msgInfo.isAnnounceAll -> "群公告"
                msgInfo.isNotifyAll -> "@所有人"
                msgInfo.isAtMe -> "@我"
                else -> "@${msgInfo.mentionedUsers.size}人"
            }
            result = result.replace($$"$mentionedUsers", atStr)
        }

        return result
    }

    @SuppressLint("SetTextI18n")
    override fun onCreateView(
        param: XC_MethodHook.MethodHookParam,
        view: View
    ) {
        val tag = view.tag ?: return
        val msgInfo = WeChatMessageViewApi.getMsgInfoFromParam(param)
        val text = getFormattedText(msgInfo)

        val time = tag.reflekt()
            .firstField {
                name = "timeTV"
                superclass()
            }
            .get() as? TextView? ?: return

        val context = time.context

        if (isAlwaysVisible) {
            time.visibility = View.VISIBLE
        } else {
            if (!time.isVisible) return
        }

        time.text = text

        // Dynamic text color configuration based on system theme
        val rawColor = if (context.isDarkMode) textColorDark else textColorLight
        val parsedColor = runCatching { rawColor.toColorInt() }.getOrElse { Color.GRAY }
        time.setTextColor(parsedColor)

        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize.toFloat())

        // 1. Convert 12dp to pixels dynamically so it matches standard screen-edge spacing
        val edgeMarginPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            12f,
            context.resources.displayMetrics
        ).toInt()

        // 2. Make the paddings above and below the time smaller (2dp)
        val verticalPaddingPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            2f,
            context.resources.displayMetrics
        ).toInt()
        // 每条消息 bind 都无条件 setPadding 会触发 requestLayout，
        // 而这里是在 onBindView(after) 里调用，改高度会让列表滚动锚点在测量后漂移。
        if (time.paddingTop != verticalPaddingPx || time.paddingBottom != verticalPaddingPx) {
            time.setPadding(time.paddingLeft, verticalPaddingPx, time.paddingRight, verticalPaddingPx)
        }

        val parent = time.parent as? RelativeLayout
        val lp = time.layoutParams as? RelativeLayout.LayoutParams
        if (lp != null && parent != null) {
            val newMarginStart: Int
            val newMarginEnd: Int
            val newGravity: Int
            var rulesChanged = false
            val rules = lp.getRules()
            fun hasRule(rule: Int) = rule != 0 && rules[rule] != 0
            if (isAlwaysCentered || msgInfo.type?.isSystem == true) {
                if (!hasRule(RelativeLayout.CENTER_HORIZONTAL)) { lp.addRule(RelativeLayout.CENTER_HORIZONTAL, -1); rulesChanged = true }
                if (hasRule(RelativeLayout.ALIGN_PARENT_START)) { lp.removeRule(RelativeLayout.ALIGN_PARENT_START); rulesChanged = true }
                if (hasRule(RelativeLayout.ALIGN_PARENT_END)) { lp.removeRule(RelativeLayout.ALIGN_PARENT_END); rulesChanged = true }
                newMarginStart = 0
                newMarginEnd = 0
                newGravity = Gravity.CENTER_HORIZONTAL
            } else {
                if (hasRule(RelativeLayout.CENTER_HORIZONTAL)) { lp.removeRule(RelativeLayout.CENTER_HORIZONTAL); rulesChanged = true }
                if (msgInfo.isSelfSender) {
                    if (hasRule(RelativeLayout.ALIGN_PARENT_START)) { lp.removeRule(RelativeLayout.ALIGN_PARENT_START); rulesChanged = true }
                    if (!hasRule(RelativeLayout.ALIGN_PARENT_END)) { lp.addRule(RelativeLayout.ALIGN_PARENT_END, -1); rulesChanged = true }
                    newMarginEnd = edgeMarginPx
                    newMarginStart = 0
                    newGravity = Gravity.END
                } else {
                    if (hasRule(RelativeLayout.ALIGN_PARENT_END)) { lp.removeRule(RelativeLayout.ALIGN_PARENT_END); rulesChanged = true }
                    if (!hasRule(RelativeLayout.ALIGN_PARENT_START)) { lp.addRule(RelativeLayout.ALIGN_PARENT_START, -1); rulesChanged = true }
                    newMarginStart = edgeMarginPx
                    newMarginEnd = 0
                    newGravity = Gravity.START
                }
            }
            // 保存初始竖直规则：从「下方」切回「上方」时精确恢复，避免残留偏移导致消息错乱
            val initial = initialLayouts.getOrPut(time) {
                InitialLayout(lp.getRules().copyOf(), lp.topMargin)
            }
            // 「消息下方」：只有能确认内容锚点、且加入 BELOW 后不会形成依赖环时才启用；
            // 否则安全退回「上方」，杜绝 RelativeLayout 循环依赖闪退。
            val belowAnchor = if (position == "below") findContentAnchor(tag, parent, time) else null
            val safeAnchor = if (belowAnchor != null) {
                val timeId = ensureViewId(time)
                val anchorId = ensureViewId(belowAnchor)
                // 微信原布局常让内容容器 BELOW timeTV，先解除这条反向依赖
                detachAnchorFromTime(belowAnchor, time, verticalPaddingPx)
                if (wouldCreateCycle(parent, timeId, anchorId)) {
                    WeLogger.w(TAG, "消息时间下方：检测到 RelativeLayout 依赖环，已安全退回上方")
                    null
                } else belowAnchor
            } else null
            if (safeAnchor != null) {
                val anchorId = safeAnchor.id
                for (r in VERTICAL_POSITION_RULES) {
                    if (r != RelativeLayout.BELOW && lp.getRule(r) != 0) {
                        lp.removeRule(r)
                        rulesChanged = true
                    }
                }
                if (lp.getRule(RelativeLayout.BELOW) != anchorId) {
                    lp.addRule(RelativeLayout.BELOW, anchorId)
                    rulesChanged = true
                }
            } else {
                if (restoreVerticalRules(lp, initial)) rulesChanged = true
            }
            val newTopMargin = if (safeAnchor != null) verticalPaddingPx else initial.topMargin
            // 只有规则/边距/重力真的变了才写回；setter 每次都会 requestLayout，
            // 无条件写回会让 bind 后的 RecyclerView 反复重排、滚动位置漂移。
            if (rulesChanged || lp.marginStart != newMarginStart || lp.marginEnd != newMarginEnd ||
                lp.topMargin != newTopMargin || time.gravity != newGravity
            ) {
                lp.marginStart = newMarginStart
                lp.marginEnd = newMarginEnd
                lp.topMargin = newTopMargin
                time.gravity = newGravity
                time.layoutParams = lp
            }
        }
    }

    private data class InitialLayout(val rules: IntArray, val topMargin: Int)

    private val initialLayouts =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, InitialLayout>())

    private val VERTICAL_DEPENDENCY_RULES = intArrayOf(
        RelativeLayout.BELOW, RelativeLayout.ABOVE,
        RelativeLayout.ALIGN_TOP, RelativeLayout.ALIGN_BOTTOM, RelativeLayout.ALIGN_BASELINE
    )

    private val VERTICAL_POSITION_RULES = intArrayOf(
        RelativeLayout.ALIGN_PARENT_TOP, RelativeLayout.ALIGN_TOP,
        RelativeLayout.ALIGN_PARENT_BOTTOM, RelativeLayout.ALIGN_BOTTOM,
        RelativeLayout.BELOW, RelativeLayout.ABOVE, RelativeLayout.CENTER_VERTICAL
    )

    /** 解除内容容器对 timeTV 的竖直反向依赖，避免 time BELOW content 后形成环。 */
    private fun detachAnchorFromTime(anchor: View, time: TextView, gapPx: Int) {
        if (time.id == View.NO_ID) return
        val alp = anchor.layoutParams as? RelativeLayout.LayoutParams ?: return
        var changed = false
        for (r in VERTICAL_DEPENDENCY_RULES) {
            if (alp.getRule(r) == time.id) {
                alp.removeRule(r)
                changed = true
            }
        }
        if (changed) {
            // 失去 BELOW timeTV 后补顶部锚点，并按时间高度留出间距，避免内容整体上移压住时间
            if (alp.getRule(RelativeLayout.ALIGN_PARENT_TOP) == 0 &&
                alp.getRule(RelativeLayout.ALIGN_TOP) == 0 &&
                alp.getRule(RelativeLayout.ABOVE) == 0
            ) {
                alp.addRule(RelativeLayout.ALIGN_PARENT_TOP, -1)
                alp.topMargin = maxOf(alp.topMargin, time.measuredHeight + gapPx)
            }
            anchor.layoutParams = alp
        }
    }

    /** 检测加入 timeId -> targetId 这条 BELOW 依赖后，RelativeLayout 是否出现环。 */
    private fun wouldCreateCycle(parent: RelativeLayout, timeId: Int, targetId: Int): Boolean {
        if (timeId == View.NO_ID || targetId == View.NO_ID || timeId == targetId) return true
        val edges = HashMap<Int, MutableSet<Int>>()
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.id == View.NO_ID) continue
            val clp = child.layoutParams as? RelativeLayout.LayoutParams ?: continue
            for (r in VERTICAL_DEPENDENCY_RULES) {
                val anchorId = clp.getRule(r)
                if (anchorId != 0 && anchorId != -1) {
                    edges.getOrPut(child.id) { HashSet() }.add(anchorId)
                }
            }
        }
        edges.getOrPut(timeId) { HashSet() }.add(targetId)
        val visited = HashSet<Int>()
        fun reachesFrom(start: Int): Boolean {
            if (start == timeId) return true
            if (!visited.add(start)) return false
            return edges[start]?.any { reachesFrom(it) } == true
        }
        return reachesFrom(targetId)
    }

    private fun restoreVerticalRules(
        lp: RelativeLayout.LayoutParams,
        initial: InitialLayout
    ): Boolean {
        var changed = false
        for (r in VERTICAL_POSITION_RULES) {
            val cur = lp.getRule(r)
            val orig = initial.rules.getOrNull(r) ?: 0
            if (cur != orig) {
                if (orig == 0) lp.removeRule(r) else lp.addRule(r, orig)
                changed = true
            }
        }
        if (lp.topMargin != initial.topMargin) {
            lp.topMargin = initial.topMargin
            changed = true
        }
        return changed
    }

    private fun findContentAnchor(tag: Any, parent: RelativeLayout, time: TextView): View? {
        // 只认 view holder 明确给出的消息主体容器，不做「面积最大」猜测：
        // 猜错锚点会把时间排到头像/状态栏等错误位置，造成消息错乱。
        val mainContent = runCatching {
            tag.javaClass.methods.firstOrNull {
                it.name == "getMainContainerView" && it.parameterCount == 0 &&
                    View::class.java.isAssignableFrom(it.returnType)
            }?.invoke(tag) as? View
        }.getOrNull() ?: return null
        return directChildOf(parent, mainContent)
    }

    private fun directChildOf(parent: ViewGroup, target: View): View? {
        var current: View? = target
        while (current != null && current !== parent) {
            val next = current.parent as? View ?: return null
            if (next === parent) return current
            current = next
        }
        return null
    }

    private fun ensureViewId(view: View): Int {
        if (view.id == View.NO_ID) view.id = View.generateViewId()
        return view.id
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var displayFormatInput by remember { mutableStateOf(TextFieldValue(displayFormat)) }
            var timeFormatInput by remember { mutableStateOf(timeFormat) }
            var textSizeInputRaw by remember { mutableStateOf(textSize.toString()) }
            var isAlwaysCenteredInput by remember { mutableStateOf(isAlwaysCentered) }
            var isAlwaysVisibleInput by remember { mutableStateOf(isAlwaysVisible) }
            var textColorLightInput by remember { mutableStateOf(textColorLight) }
            var textColorDarkInput by remember { mutableStateOf(textColorDark) }
            var positionInput by remember { mutableStateOf(position) }
            var isFocused by remember { mutableStateOf(false) }

            val insertPlaceholder = { placeholder: String ->
                val selection = displayFormatInput.selection
                val text = displayFormatInput.text
                if (isFocused) {
                    val newText = text.substring(0, selection.start) + placeholder + text.substring(selection.end)
                    val newSelection = TextRange(selection.start + placeholder.length)
                    displayFormatInput = TextFieldValue(newText, newSelection)
                } else {
                    val newText = text + placeholder
                    val newSelection = TextRange(newText.length)
                    displayFormatInput = TextFieldValue(newText, newSelection)
                }
            }

            AlertDialogContent(
                title = { Text("消息时间增强") },
                text = {
                    DefaultColumn(Modifier.verticalScroll(rememberScrollState())) {
                        TextField(
                            value = displayFormatInput,
                            onValueChange = { displayFormatInput = it },
                            label = { Text("显示格式模板") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { isFocused = it.isFocused }
                        )

                        Text("点击插入占位符:")

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        ) {
                            val placeholders = listOf(
                                $$"$time",
                                $$"$relativeTime",
                                $$"$type",
                                $$"$msgId",
                                $$"$msgSvrId",
                                $$"$mentionedUsers"
                            )
                            placeholders.forEach { ph ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.secondaryContainer)
                                        .clickable { insertPlaceholder(ph) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = ph,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }

                        TextField(
                            value = timeFormatInput,
                            onValueChange = { timeFormatInput = it },
                            label = { Text("时间格式") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        TextField(
                            value = textSizeInputRaw,
                            onValueChange = { textSizeInputRaw = it.filter { c -> c.isDigit() } },
                            label = { Text("字体大小") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        TextField(
                            value = textColorLightInput,
                            onValueChange = { textColorLightInput = it },
                            label = { Text("字体颜色 (亮色模式)") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text("时间位置", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("above" to "消息上方", "below" to "消息下方").forEach { (value, label) ->
                                val selected = positionInput == value
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.secondaryContainer
                                        )
                                        .clickable { positionInput = value }
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }

                        TextField(
                            value = textColorDarkInput,
                            onValueChange = { textColorDarkInput = it },
                            label = { Text("字体颜色 (暗色模式)") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        ListItem(
                            modifier = Modifier.clickable {
                                isAlwaysCenteredInput = !isAlwaysCenteredInput
                            },
                            trailingContent = {
                                Switch(
                                    checked = isAlwaysCenteredInput,
                                    onCheckedChange = null
                                )
                            },
                            supportingContent = { Text("时间是否始终居中, 不根据发送方居左居右") },
                            headlineContent = { Text("时间居中显示") },
                        )
                        ListItem(
                            modifier = Modifier.clickable {
                                isAlwaysVisibleInput = !isAlwaysVisibleInput
                            },
                            trailingContent = {
                                Switch(
                                    checked = isAlwaysVisibleInput,
                                    onCheckedChange = null
                                )
                            },
                            supportingContent = { Text("是否强制显示每条消息的时间") },
                            headlineContent = { Text("显示每条消息时间") },
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val textSizeInput = textSizeInputRaw.toIntOrNull()
                        if (textSizeInput == null || textSizeInput <= 0) {
                            showToast(context, "数字格式不正确!")
                            return@Button
                        }

                        displayFormat = displayFormatInput.text
                        timeFormat = timeFormatInput
                        textSize = textSizeInput
                        isAlwaysCentered = isAlwaysCenteredInput
                        isAlwaysVisible = isAlwaysVisibleInput
                        textColorLight = textColorLightInput
                        textColorDark = textColorDarkInput
                        val positionChanged = position != positionInput
                        position = positionInput
                        if (positionChanged) showToast(context, "已保存，重新进入聊天生效")
                        onDismiss()
                    }) { Text("确定") }
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
            )
        }
    }
}
