package h.Hchat.ui.miuix

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import h.Hchat.hooks.items.groupmanage.AutoJoinMode
import h.Hchat.hooks.items.groupmanage.GroupAccountChangedException
import h.Hchat.hooks.items.groupmanage.GroupAccountUnavailableException
import h.Hchat.hooks.items.groupmanage.GroupBatch
import h.Hchat.hooks.items.groupmanage.GroupCandidates
import h.Hchat.hooks.items.groupmanage.GroupManagementSettings
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.FeatureSettingsProvider
import h.Hchat.utils.HLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import java.util.concurrent.atomic.AtomicBoolean

private val autoJoinChoices = listOf(
    PopupChoice("接受所有私聊邀请", AutoJoinMode.ALL.name),
    PopupChoice("仅接受白名单", AutoJoinMode.WHITELIST.name),
    PopupChoice("拒绝黑名单", AutoJoinMode.BLACKLIST.name)
)

@Composable
internal fun AutoJoinGroupPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    var enabled by remember(context) { mutableStateOf(GroupManagementSettings.enabledSince(context) > 0L) }
    var mode by remember(context) { mutableStateOf(GroupManagementSettings.autoJoinMode(context)) }
    var inviters by remember(context, mode) { mutableStateOf(GroupManagementSettings.autoJoinInviters(context, mode)) }
    var picker by remember { mutableStateOf<ContactPickerRequest?>(null) }
    val listState = rememberLazyListState()
    SettingsRouteTransition(
        targetState = picker,
        label = "AutoJoinGroupRoute",
        depthOf = { if (it == null) 0 else 1 }
    ) { request ->
        if (request == null) {
            GroupPage(provider, onBack, listState) {
                item {
                    SettingsCard {
                        SwitchRow(enabled, provider.title(), provider.subtitle()) { checked ->
                            GroupManagementSettings.setAutoJoinEnabled(context, checked)
                            enabled = checked
                        }
                        InsetDivider()
                        PopupChoiceRow(
                            title = "邀请处理方式",
                            summary = autoJoinChoices.first { it.value == mode.name }.label,
                            options = autoJoinChoices,
                            currentValue = mode.name,
                            onValueChanged = { value ->
                                val selected = AutoJoinMode.valueOf(value)
                                GroupManagementSettings.setAutoJoinMode(context, selected)
                                mode = selected
                            }
                        )
                        if (mode != AutoJoinMode.ALL) {
                            InsetDivider()
                            val selectedMode = mode
                            val whitelist = selectedMode == AutoJoinMode.WHITELIST
                            val title = if (whitelist) "邀请人白名单" else "邀请人黑名单"
                            val summary = when {
                                inviters.isNotEmpty() -> "已选 ${inviters.size} 位联系人"
                                whitelist -> "名单为空时不接受邀请"
                                else -> "名单为空时接受所有私聊邀请"
                            }
                            ActionRow(title, summary) {
                                picker = ContactPickerRequest(
                                    title = title,
                                    mode = ContactPickerMode.FRIENDS,
                                    multiSelect = true,
                                    existingValue = formatIds(inviters),
                                    onValue = { value ->
                                        val ids = parseIds(value)
                                        GroupManagementSettings.setAutoJoinInviters(context, selectedMode, ids)
                                        if (mode == selectedMode) inviters = ids
                                    },
                                    enableLabels = true,
                                    preserveMissingSelections = true
                                )
                            }
                        }
                    }
                }
            }
        } else {
            ContactPickerPage(context, request, onBack = { picker = null }) { picked ->
                request.onValue(formatIds(picked.map { it.id }))
                picker = null
            }
        }
    }
}

private data class PendingGroupDeletion(val groups: List<ContactOption>, val deleteChatRecords: Boolean)

@Composable
internal fun GroupBatchPage(
    context: Context,
    provider: FeatureSettingsProvider,
    batch: GroupBatch,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val deleting = batch == GroupBatch.DELETE
    val stop = remember { AtomicBoolean() }
    val prefs = remember(context) { HchatStorage.preferences(context, GroupManagementSettings.PREFS_NAME) }
    var deleteChatRecords by remember(prefs) {
        mutableStateOf(prefs.getBoolean(GroupManagementSettings.KEY_DELETE_CHAT_RECORDS, false))
    }
    val recordsSwitch: @Composable () -> Unit = {
        SwitchRow(deleteChatRecords, "同时删除聊天记录", "开启后清空所选群聊的本地聊天记录") { checked ->
            prefs.edit().putBoolean(GroupManagementSettings.KEY_DELETE_CHAT_RECORDS, checked).apply()
            deleteChatRecords = checked
        }
    }
    var reload by remember { mutableIntStateOf(0) }
    var candidates by remember { mutableStateOf<GroupCandidates?>(null) }
    var options by remember { mutableStateOf(emptyList<ContactOption>()) }
    var pending by remember { mutableStateOf<PendingGroupDeletion?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var total by remember { mutableIntStateOf(0) }
    var completed by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }

    LaunchedEffect(batch, reload) {
        status = null
        total = 0
        completed = 0
        try {
            val result = batch.scan()
            options = withContext(Dispatchers.IO) {
                sortPickerContacts(result.groups.mapNotNull { it.toOption(group = true) })
            }
            if (options.isNotEmpty()) {
                candidates = result
            } else {
                status = if (deleting) "没有找到无效群" else "没有找到尚未保存的群聊"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GroupAccountUnavailableException) {
            status = e.message
        } catch (e: GroupAccountChangedException) {
            status = e.message
        } catch (e: Throwable) {
            HLog.e("[Hchat:GroupManagement] 群聊扫描失败", e)
            status = "读取群聊失败，请稍后重试"
        }
    }

    val selection = candidates
    if (selection != null) {
        val request = remember(provider) {
            ContactPickerRequest(provider.title(), ContactPickerMode.GROUPS, true, "", {})
        }
        fun start(picked: List<ContactOption>, clearRecords: Boolean = false) {
            if (running || picked.isEmpty()) return
            val ids = picked.mapTo(linkedSetOf()) { it.id }
            pending = null
            candidates = null
            options = emptyList()
            total = ids.size
            status = "正在核对所选群聊…"
            running = true
            stop.set(false)
            scope.launch {
                try {
                    status = batch.execute(selection, ids, stop::get, deleteChatRecords = clearRecords) {
                        completed = it
                        if (!stop.get()) status = "正在处理群聊…"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GroupAccountChangedException) {
                    status = e.message
                } catch (e: Throwable) {
                    HLog.e("[Hchat:GroupManagement] 批量操作失败", e)
                    status = "操作中断，请重新扫描"
                } finally {
                    running = false
                }
            }
        }
        ContactPickerPage(
            context = context,
            request = request,
            onBack = onBack,
            candidates = options,
            multiConfirmText = if (deleting) "删除" else "保存",
            header = if (deleting) ({ SettingsCard { recordsSwitch() } }) else null
        ) { picked ->
            when {
                picked.isEmpty() -> Toast.makeText(context, "请选择群聊", Toast.LENGTH_SHORT).show()
                deleting -> pending = PendingGroupDeletion(picked, deleteChatRecords)
                else -> start(picked)
            }
        }
        pending?.let { deletion ->
            val records = if (deletion.deleteChatRecords) "同时清空本地聊天记录，清空后无法恢复。" else "保留聊天记录。"
            BatchDeleteConfirmDialog(
                show = true,
                message = "将从会话列表和通讯录移除所选的 ${deletion.groups.size} 个群。" + records +
                    "无效群可能包含你主动退出的群，请核对名单。",
                labels = deletion.groups.map { it.label },
                onDismiss = { pending = null },
                onConfirm = { start(deletion.groups, deletion.deleteChatRecords) }
            )
        }
        return
    }

    GroupPage(provider, onBack = {
        stop.set(true)
        onBack()
    }) {
        item {
            SettingsCard {
                InfoRow("状态", status ?: "正在扫描群聊…")
                if (total > 0) {
                    InsetDivider()
                    InfoRow("已提交", "$completed / $total")
                }
                if (running) {
                    InsetDivider()
                    ActionRow("停止处理", "保留已提交的操作") {
                        stop.set(true)
                        status = "正在停止…"
                    }
                } else if (status != null) {
                    if (deleting) {
                        InsetDivider()
                        recordsSwitch()
                    }
                    InsetDivider()
                    ActionRow("重新扫描", "") { reload++ }
                }
            }
        }
    }
}

@Composable
private fun GroupPage(
    provider: FeatureSettingsProvider,
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit
) {
    val scroll = MiuixScrollBehavior()
    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scroll,
        bottomBar = { BottomActionBar("返回", onBack) }
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 84.dp
            ),
            content = content
        )
    }
}
