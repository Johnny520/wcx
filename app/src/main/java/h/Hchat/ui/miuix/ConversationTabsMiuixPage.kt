package h.Hchat.ui.miuix

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.hooks.items.conversationgroup.ConversationGroup
import h.Hchat.hooks.items.conversationgroup.ConversationGroupStore
import h.Hchat.hooks.items.conversationtabs.ConversationTab
import h.Hchat.hooks.items.conversationtabs.ConversationTabDisplay
import h.Hchat.hooks.items.conversationtabs.ConversationTabIconGlyph
import h.Hchat.hooks.items.conversationtabs.ConversationTabIcons
import h.Hchat.hooks.items.conversationtabs.ConversationTabKind
import h.Hchat.hooks.items.conversationtabs.ConversationTabsBarState
import h.Hchat.hooks.items.conversationtabs.ConversationTabsConfig
import h.Hchat.hooks.items.conversationtabs.ConversationTabsGlassBar
import h.Hchat.hooks.items.conversationtabs.ConversationTabsIconPickResult
import h.Hchat.hooks.items.conversationtabs.ConversationTabsIconPicker
import h.Hchat.hooks.items.conversationtabs.ConversationTabsIconStore
import h.Hchat.hooks.items.conversationtabs.ConversationTabsStore
import java.util.UUID
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ConversationTabsMiuixPage(context: Context, onBack: () -> Unit) {
    val account = remember { ConversationTabsStore.accountKey() }
    var config by remember { mutableStateOf(ConversationTabsStore.load(context)) }
    var route by remember { mutableStateOf("list") }
    var draft by remember { mutableStateOf(ConversationTab("", "", ConversationTabKind.CUSTOM)) }
    var position by remember { mutableStateOf(0) }
    var alive by remember { mutableStateOf(true) }
    var previewSelectedId by remember { mutableStateOf("all") }
    val latestConfig by rememberUpdatedState(config)
    val imported = remember { mutableSetOf<String>() }
    val listState = rememberLazyListState()
    val editorState = rememberLazyListState()
    val isDark = isSystemInDarkTheme()

    val previewBitmaps = remember(config.tabs) {
        buildMap {
            for (tab in config.tabs) {
                if (tab.iconPath.isNotBlank()) {
                    ConversationTabsIconStore.loadBitmap(tab.iconPath)?.let { put(tab.iconPath, it) }
                }
            }
        }
    }

    fun message(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun save(next: ConversationTabsConfig): Boolean {
        if (account.isBlank() || account != ConversationTabsStore.accountKey()) {
            message("当前账号已变化，请返回后重新打开标签分组")
            return false
        }
        val normalized = ConversationTabsConfig.normalize(next)
        if (!ConversationTabsStore.save(context, normalized)) { message("标签配置保存失败"); return false }
        config = normalized
        return true
    }

    DisposableEffect(Unit) {
        onDispose {
            alive = false
            val retained = latestConfig.tabs.map { it.iconPath }.toSet()
            imported.filterNot { it in retained }.forEach { ConversationTabsIconStore.delete(context, it) }
        }
    }

    fun pickIcon() {
        val activity = (context as? android.app.Activity)
            ?: com.Johnny.wcx.utils.android.getTopMostActivity() ?: return
        val id = draft.id
        ConversationTabsIconPicker.launch(activity, id) { result ->
            when (result) {
                is ConversationTabsIconPickResult.Saved -> {
                    if (!alive || draft.id != id || route != "editor") {
                        ConversationTabsIconStore.delete(context, result.path)
                    } else {
                        imported.add(result.path)
                        draft = draft.copy(iconPath = result.path)
                    }
                }
                ConversationTabsIconPickResult.FAILED -> message("图片导入失败，请重新选择")
                ConversationTabsIconPickResult.CANCELLED -> Unit
            }
        }
    }

    SettingsRouteTransition(targetState = route, label = "ConversationTabsRoute",
        depthOf = { when (it) { "list" -> 0; "editor" -> 1; else -> 2 } }) { page ->
        when (page) {
            "picker" -> ConversationGroupSettingsUi.ConversationGroupConversationPickerPage(
                context = context,
                group = ConversationGroup(id = "tab-" + draft.id, name = draft.name,
                    conversationIds = draft.conversationIds.toList()),
                groups = remember { ConversationGroupStore.load(context) },
                onBack = { route = "editor" },
                onConfirm = { draft = draft.copy(conversationIds = it.toSet()); route = "editor" }
            )
            "editor" -> {
                val scroll = MiuixScrollBehavior()
                val existing = config.tabs.any { it.id == draft.id }
                val onlyAll = draft.kind == ConversationTabKind.ALL &&
                    config.tabs.count { it.kind == ConversationTabKind.ALL } <= 1
                PageScaffold(title = if (existing) "编辑标签" else "新增标签",
                    largeTitle = if (existing) "编辑标签" else "新增标签", scrollBehavior = scroll,
                    onBack = { route = "list" }, bottomBar = {
                        BottomActionBar(primaryText = "保存标签", onPrimaryClick = {
                            if (draft.name.isBlank()) message("请输入标签名称") else {
                                val oldIconPath = config.tabs.firstOrNull { it.id == draft.id }?.iconPath.orEmpty()
                                val tabs = config.tabs.filterNot { it.id == draft.id }.toMutableList()
                                tabs.add(position.coerceIn(0, tabs.size), draft)
                                if (save(config.copy(tabs = tabs))) {
                                    if (oldIconPath.isNotBlank() && oldIconPath != draft.iconPath &&
                                        config.tabs.none { it.iconPath == oldIconPath }
                                    ) {
                                        ConversationTabsIconStore.delete(context, oldIconPath)
                                    }
                                    message("标签已保存"); route = "list"
                                }
                            }
                        }, secondaryText = "返回", onSecondaryClick = { route = "list" })
                    }) { padding ->
                    LazyColumn(modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
                        state = editorState, contentPadding = PaddingValues(
                            top = padding.calculateTopPadding() + 8.dp,
                            bottom = padding.calculateBottomPadding() + 84.dp)) {
                        item { SmallTitle(text = "会话范围") }
                        item {
                            SettingsCard {
                                InputRow("标签名称", "最多 24 个字", draft.name) { draft = draft.copy(name = it.take(24)) }
                                InsetDivider()
                                PopupChoiceRow(title = "会话类型", summary = draft.kind.title,
                                    options = ConversationTabKind.values().map { PopupChoice(it.title, it.name) },
                                    currentValue = draft.kind.name, enabled = !onlyAll,
                                    onValueChanged = { raw ->
                                        val nextKind = ConversationTabKind.valueOf(raw)
                                        val nextIcon = if (ConversationTabIcons.isBuiltInOrLegacyDefault(draft.icon)) {
                                            nextKind.defaultIcon
                                        } else {
                                            draft.icon
                                        }
                                        draft = draft.copy(kind = nextKind, icon = nextIcon)
                                    })
                                if (draft.kind == ConversationTabKind.CUSTOM) {
                                    InsetDivider()
                                    ActionRow("选择会话", "已选择 " + draft.conversationIds.size + " 个；可以与其他标签重叠") {
                                        route = "picker"
                                    }
                                }
                            }
                        }
                        item { SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "标签外观") }
                        item {
                            SettingsCard {
                                PopupChoiceRow(title = "显示方式", summary = draft.display.title,
                                    options = ConversationTabDisplay.values().map { PopupChoice(it.title, it.name) },
                                    currentValue = draft.display.name,
                                    onValueChanged = { draft = draft.copy(display = ConversationTabDisplay.valueOf(it)) })
                                if (draft.display != ConversationTabDisplay.NAME) {
                                    InsetDivider()
                                    ConversationTabPresetIconGrid(
                                        selectedIcon = draft.icon,
                                        kind = draft.kind,
                                        hasCustomImage = draft.iconPath.isNotBlank(),
                                        isDark = isDark,
                                        onSelectPreset = { key ->
                                            draft = draft.copy(icon = key, iconPath = "")
                                        }
                                    )
                                    InsetDivider()
                                    val customSymbol = if (draft.icon.startsWith("sf:")) "" else draft.icon
                                    InputRow("自定义字符图标", "留空使用上方预设矢量图标", customSymbol) {
                                        draft = draft.copy(
                                            icon = if (it.isBlank()) draft.kind.defaultIcon else it.take(16)
                                        )
                                    }
                                    InsetDivider()
                                    ActionRow("自定义图片图标", if (draft.iconPath.isBlank()) "从系统文件管理器选择图片" else "已选择图片，点击更换") { pickIcon() }
                                    if (draft.iconPath.isNotBlank()) {
                                        InsetDivider()
                                        ActionRow("移除图片图标", "改用上方矢量图标或字符图标") { draft = draft.copy(iconPath = "") }
                                    }
                                }
                                InsetDivider()
                                val count = config.tabs.size + if (existing) 0 else 1
                                PopupChoiceRow(title = "标签位置", summary = "第 " + (position + 1) + " 个",
                                    options = (0 until count).map { PopupChoice("第 " + (it + 1) + " 个", it.toString()) },
                                    currentValue = position.toString(), onValueChanged = { position = it.toInt() })
                            }
                        }
                        if (existing && !onlyAll) item {
                            SettingsCard(modifier = Modifier.padding(top = 10.dp)) {
                                ActionRow("删除标签", "只移除这个标签，不修改会话和聊天记录") {
                                    if (save(config.copy(tabs = config.tabs.filterNot { it.id == draft.id }))) route = "list"
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                val scroll = MiuixScrollBehavior()
                val activePreviewId = if (config.tabs.any { it.id == previewSelectedId }) {
                    previewSelectedId
                } else {
                    config.tabs.firstOrNull()?.id ?: "all"
                }
                PageScaffold(title = "标签分组", largeTitle = "标签分组", scrollBehavior = scroll,
                    onBack = onBack, bottomBar = { BottomActionBar(primaryText = "返回", onPrimaryClick = onBack) }) { padding ->
                    LazyColumn(modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
                        state = listState, contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp,
                            bottom = padding.calculateBottomPadding() + 84.dp)) {
                        item {
                            SettingsCard {
                                SwitchRow(checked = config.enabled, title = "启用标签分组",
                                    summary = "在微信会话首页上方显示液态玻璃分段标签栏",
                                    onCheckedChange = { save(config.copy(enabled = it)) })
                                if (config.enabled) {
                                    InsetDivider()
                                    SwitchRow(checked = config.showUnreadBadges, title = "显示分组未读数",
                                        summary = "在每个分组标签右上角显示未读消息数角标",
                                        onCheckedChange = { save(config.copy(showUnreadBadges = it)) })
                                }
                            }
                        }
                        if (config.enabled) {
                            item { SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "效果预览") }
                            item {
                                SettingsCard {
                                    val previewBackdrop = rememberLayerBackdrop()
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .matchParentSize()
                                                .layerBackdrop(previewBackdrop)
                                                .background(if (isDark) Color(0xFF141416) else Color(0xFFF6F7FA))
                                        )
                                        val sampleUnreadCounts = remember(config.tabs) {
                                            config.tabs.associate { tab ->
                                                tab.id to when (tab.kind) {
                                                    ConversationTabKind.ALL -> 128
                                                    ConversationTabKind.UNREAD -> 128
                                                    ConversationTabKind.GROUP -> 87
                                                    ConversationTabKind.PRIVATE -> 3
                                                    ConversationTabKind.OFFICIAL -> 38
                                                    ConversationTabKind.CUSTOM -> 5
                                                }
                                            }
                                        }
                                        ConversationTabsGlassBar(
                                            state = ConversationTabsBarState(
                                                tabs = config.tabs,
                                                selectedId = activePreviewId,
                                                icons = previewBitmaps,
                                                unreadCounts = if (config.showUnreadBadges) sampleUnreadCounts else emptyMap(),
                                                showUnreadBadges = config.showUnreadBadges,
                                                isDark = isDark
                                            ),
                                            onSelect = { previewSelectedId = it },
                                            externalBackdrop = previewBackdrop
                                        )
                                    }
                                }
                            }
                            item { SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "标签") }
                            config.tabs.forEachIndexed { index, tab ->
                                item(key = tab.id) {
                                    SettingsCard(modifier = Modifier.padding(top = 6.dp)) {
                                        ConversationTabListRow(
                                            tab = tab,
                                            bitmap = previewBitmaps[tab.iconPath],
                                            isDark = isDark,
                                            onClick = {
                                                draft = tab; position = index; route = "editor"
                                            }
                                        )
                                    }
                                }
                            }
                            if (config.tabs.size < ConversationTabsConfig.MAX_TABS) item {
                                SettingsCard(modifier = Modifier.padding(top = 10.dp)) {
                                    ActionRow("新增标签", "按会话类型分类，或自选会话") {
                                        draft = ConversationTab(UUID.randomUUID().toString(), "", ConversationTabKind.CUSTOM)
                                        position = config.tabs.size; route = "editor"
                                    }
                                }
                            }
                            item { SmallTitle(text = "全部保留原生首页；分类标签展开已有分组与公众号中的会话，不移动原始会话。图标后台缩放并缓存。") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationTabListRow(
    tab: ConversationTab,
    bitmap: android.graphics.Bitmap?,
    isDark: Boolean,
    onClick: () -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    val pressFeedbackColor = rememberPressFeedbackColor(pressed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(pressFeedbackColor)
            .responsiveTap(
                onClick = onClick,
                onPressedChange = { pressed = it }
            )
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.05f)),
            contentAlignment = Alignment.Center
        ) {
            ConversationTabIconGlyph(
                icon = tab.icon,
                kind = tab.kind,
                bitmap = bitmap,
                selected = true,
                tintColor = MiuixTheme.colorScheme.onSurface,
                size = 17.dp
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = tab.name, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
            Text(
                text = tab.kind.title + " · " + tab.display.title,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 12.sp
            )
        }
        Text(text = "›", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 22.sp)
    }
}

@Composable
private fun ConversationTabPresetIconGrid(
    selectedIcon: String,
    kind: ConversationTabKind,
    hasCustomImage: Boolean,
    isDark: Boolean,
    onSelectPreset: (String) -> Unit
) {
    val activeKey = if (hasCustomImage) null else ConversationTabIcons.resolvePreset(selectedIcon, kind)?.key
    val rows = remember { ConversationTabIcons.presets.chunked(6) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "内置矢量图标",
            color = MiuixTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium
        )
        rows.forEach { rowPresets ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                rowPresets.forEach { preset ->
                    val selected = activeKey == preset.key
                    val tileBg = when {
                        selected && isDark -> Color.White.copy(alpha = 0.20f)
                        selected -> Color.Black.copy(alpha = 0.09f)
                        isDark -> Color.White.copy(alpha = 0.06f)
                        else -> Color.Black.copy(alpha = 0.035f)
                    }
                    val tileBorder = when {
                        selected && isDark -> Color.White.copy(alpha = 0.34f)
                        selected -> Color.Black.copy(alpha = 0.22f)
                        else -> Color.Transparent
                    }
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(tileBg, CircleShape)
                            .border(width = 1.dp, color = tileBorder, shape = CircleShape)
                            .clickable { onSelectPreset(preset.key) },
                        contentAlignment = Alignment.Center
                    ) {
                        ConversationTabIconGlyph(
                            icon = preset.key,
                            kind = kind,
                            bitmap = null,
                            selected = selected,
                            tintColor = if (selected) {
                                MiuixTheme.colorScheme.onSurface
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            },
                            size = 19.dp
                        )
                    }
                }
            }
        }
    }
}
