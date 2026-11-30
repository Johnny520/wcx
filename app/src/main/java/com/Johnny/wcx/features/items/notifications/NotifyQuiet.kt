package com.Johnny.wcx.features.items.notifications

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.ContactsSelector
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.TargetProcesses
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * 通知免打扰：在指定时段或始终，不弹出新消息通知（例外会话照常提醒）。
 *
 * 实现方式：在微信「处理通知」入口处跳过原方法，从而不生成通知、不响铃震动。
 * 锚点与「通知进化」共用同一条日志特征；锚点解析失败时功能整体不生效，不影响微信。
 */
@Feature(
    name = "通知免打扰",
    categories = ["通知"],
    description = "指定时段或始终不弹新消息通知，可设置例外会话"
)
object NotifyQuiet : ClickableFeature(), IResolveDex {

    private const val TAG = "NotifyQuiet"

    private const val KEY_ALWAYS = "notify_quiet_always"
    private const val KEY_TIMEFRAME = "notify_quiet_timeframe"
    private const val KEY_START = "notify_quiet_start"
    private const val KEY_END = "notify_quiet_end"
    private const val KEY_EXCEPT = "notify_quiet_except"

    /** 微信通知在主进程 / 推送进程都会处理，两个进程都要 hook 才完整。 */
    override val shouldLoadInCurrentProcess: Boolean
        get() = TargetProcesses.isInMain || TargetProcesses.currentType == TargetProcesses.PROC_PUSH

    private val methodDealNotify by dexMethod(allowFailure = true) {
        searchPackages("com.tencent.mm.booter.notification")
        matcher {
            paramCount(6)
            usingEqStrings("jacks dealNotify, talker:%s, msgtype:%d, tipsFlag:%d, isRevokeMesasge:%B content:%s")
        }
    }

    private fun alwaysOn(): Boolean = runCatching { WePrefs.getBoolOrDef(KEY_ALWAYS, false) }.getOrDefault(false)

    private fun timeframeOn(): Boolean = runCatching { WePrefs.getBoolOrDef(KEY_TIMEFRAME, true) }.getOrDefault(true)

    private fun startHour(): Int = runCatching { WePrefs.getIntOrDef(KEY_START, 23) }.getOrDefault(23)

    private fun endHour(): Int = runCatching { WePrefs.getIntOrDef(KEY_END, 7) }.getOrDefault(7)

    private fun exceptSet(): Set<String> =
        runCatching { WePrefs.getStringSetOrDef(KEY_EXCEPT, emptySet()) }.getOrDefault(emptySet())

    override fun onEnable() {
        if (methodDealNotify.isPlaceholder) {
            WeLogger.e(TAG, "dealNotify 锚点未解析，通知免打扰不会生效")
            return
        }
        val isVoid = runCatching { methodDealNotify.method.returnType == java.lang.Void.TYPE }.getOrDefault(false)
        if (!isVoid) {
            WeLogger.e(TAG, "dealNotify 返回值不是 void，为避免影响微信不做拦截")
            return
        }
        methodDealNotify.hookBefore {
            runCatching {
                val talker = args.getOrNull(1) as? String ?: return@hookBefore
                if (shouldSilence(talker)) result = null
            }.onFailure { WeLogger.e(TAG, "hook failed", it) }
        }
        WeLogger.i(TAG, "enabled")
    }

    private fun shouldSilence(talker: String): Boolean {
        if (talker in exceptSet()) return false
        if (alwaysOn()) return true
        if (!timeframeOn()) return false
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val start = startHour().coerceIn(0, 23)
        val end = endHour().coerceIn(0, 23)
        return if (start == end) false
        else if (start < end) hour in start until end
        else hour >= start || hour < end
    }

    // ==================== 设置界面 ====================

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var alwaysState by remember { mutableStateOf(alwaysOn()) }
            var timeframeState by remember { mutableStateOf(timeframeOn()) }
            var startState by remember { mutableStateOf(startHour().toString()) }
            var endState by remember { mutableStateOf(endHour().toString()) }
            var exceptState by remember { mutableStateOf(exceptSet()) }
            var contacts by remember { mutableStateOf<List<IWeContact>>(emptyList()) }

            LaunchedEffect(Unit) {
                contacts = withContext(Dispatchers.IO) {
                    runCatching {
                        val friends: List<IWeContact> = WeDatabaseApi.getContacts()
                        val groups: List<IWeContact> = WeDatabaseApi.getGroups()
                        friends + groups
                    }.getOrDefault(emptyList())
                }
            }

            AlertDialogContent(
                title = { Text("通知免打扰") },
                text = {
                    DefaultColumn(scrollable = true) {
                        ListItem(
                            modifier = Modifier.clickable { alwaysState = !alwaysState },
                            headlineContent = { Text("始终不提醒") },
                            trailingContent = { Switch(checked = alwaysState, onCheckedChange = null) }
                        )
                        ListItem(
                            modifier = Modifier.clickable { timeframeState = !timeframeState },
                            headlineContent = { Text("时段内不提醒") },
                            trailingContent = { Switch(checked = timeframeState, onCheckedChange = null) }
                        )
                        if (timeframeState && !alwaysState) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = startState,
                                    onValueChange = { v -> startState = v.filter { it.isDigit() }.take(2) },
                                    label = { Text("开始（时）") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = endState,
                                    onValueChange = { v -> endState = v.filter { it.isDigit() }.take(2) },
                                    label = { Text("结束（时）") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        ListItem(
                            modifier = Modifier.clickable {
                                showComposeDialog(context) {
                                    ContactsSelector(
                                        title = "例外会话（照常提醒）",
                                        contacts = contacts,
                                        initialSelectedWxIds = exceptState,
                                        onDismiss = onDismiss,
                                        onConfirm = { selected ->
                                            exceptState = selected
                                            onDismiss()
                                        }
                                    )
                                }
                            },
                            headlineContent = { Text("例外会话") },
                            supportingContent = {
                                Text(if (exceptState.isEmpty()) "无" else "${exceptState.size} 个")
                            }
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        runCatching {
                            WePrefs.putBool(KEY_ALWAYS, alwaysState)
                            WePrefs.putBool(KEY_TIMEFRAME, timeframeState)
                            WePrefs.putInt(KEY_START, startState.toIntOrNull()?.coerceIn(0, 23) ?: 23)
                            WePrefs.putInt(KEY_END, endState.toIntOrNull()?.coerceIn(0, 23) ?: 7)
                            WePrefs.putStringSet(KEY_EXCEPT, exceptState)
                            showToast(context, "已保存")
                        }.onFailure {
                            WeLogger.e(TAG, "save failed", it)
                            showToast(context, "保存失败：" + it.message)
                        }
                        onDismiss()
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }
}
