package com.Johnny.wcx.features.items.chat

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.Johnny.wcx.activity.TransparentActivity
import com.Johnny.wcx.features.api.core.WeDatabaseApi
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.core.models.IWeContact
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.SingleContactSelector
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.RequestFullScreenDialog
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import com.Johnny.wcx.utils.fs.KnownPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CancellationException
import kotlin.io.path.absolutePathString

@Feature(
    name = "定时发送消息",
    categories = ["聊天"],
    description = "在指定时间发送消息到群聊或私聊，支持每天重复或单次发送，支持多种消息类型"
)
object ScheduledMessage : ClickableFeature() {

    private const val TAG = "ScheduledMessage"

    private const val ALARM_ACTION = "com.Johnny.wcx.SCHEDULED_MESSAGE"
    private const val EXTRA_SCHEDULE_ID = "schedule_id"

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class MessageSegment(
        val type: MessageType,
        val content: String = "",
        val filePath: String = "",
        val duration: Int = 0
    ) : java.io.Serializable

    @Serializable
    data class ScheduleConfig(
        val id: String,
        val talker: String,
        val talkerName: String,
        val messageType: MessageType = MessageType.TEXT,
        val content: String = "",
        val filePath: String = "",
        val duration: Int = 0,
        val hour: Int = 9,
        val minute: Int = 0,
        val repeatDaily: Boolean = true,
        var enabled: Boolean = true,
        val oneTimeOnly: Boolean = false,
        var nextSendTime: Long = 0,
        val segments: List<MessageSegment> = emptyList()
    ) : java.io.Serializable

    enum class MessageType(val description: String) {
        TEXT("文本"),
        IMAGE("图片"),
        VOICE("语音"),
        VIDEO("视频"),
        FILE("文件"),
        LINK("链接")
    }

    private var schedules by prefOption("scheduled_messages", emptyList<ScheduleConfig>())
    private val activeAlarms = ConcurrentHashMap<String, PendingIntent>()
    private val timerJobs = ConcurrentHashMap<String, Job>()

    /** 同一触发时刻只处理一次：进程内定时器与 AlarmManager 双源同刻触发时去重。 */
    private val firedSlots = ConcurrentHashMap<String, Boolean>()

    private lateinit var alarmReceiver: BroadcastReceiver

    override fun onEnable() {
        alarmReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val scheduleId = intent?.getStringExtra(EXTRA_SCHEDULE_ID) ?: return
                CoroutineScope(Dispatchers.IO).launch {
                    handleScheduleTrigger(scheduleId)
                }
            }
        }

        runCatching {
            val filter = IntentFilter(ALARM_ACTION)
            // Android 13+ 必须声明接收器导出标志，否则注册抛 SecurityException
            ContextCompat.registerReceiver(
                HostInfo.application,
                alarmReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onFailure {
            WeLogger.e(TAG, "failed to register alarm receiver", it)
        }

        runCatching {
            schedules.filter { it.enabled }.forEach { schedule ->
                scheduleAlarm(schedule)
            }
        }.onFailure {
            WeLogger.e(TAG, "failed to schedule alarms", it)
        }
    }

    override fun onDisable() {
        activeAlarms.values.forEach { it.cancel() }
        activeAlarms.clear()
        timerJobs.values.forEach { it.cancel() }
        timerJobs.clear()
        runCatching {
            HostInfo.application.unregisterReceiver(alarmReceiver)
        }.onFailure {
            WeLogger.e(TAG, "failed to unregister alarm receiver", it)
        }
    }

    private fun scheduleAlarm(schedule: ScheduleConfig, allowCatchUp: Boolean = true) {
        val context = HostInfo.application
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(ALARM_ACTION).apply {
            putExtra(EXTRA_SCHEDULE_ID, schedule.id)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            schedule.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val triggerTime =
            if (allowCatchUp) calculateNextTriggerTime(schedule) else calculateNextOccurrence(schedule)
        if (triggerTime <= 0) return
        schedule.nextSendTime = triggerTime
        updateSchedule(schedule)

        // 进程内定时器：只要微信进程存活就保证准点触发，不受系统闹钟权限/省电策略影响
        scheduleInProcess(schedule)

        runCatching {
            val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    alarmManager.canScheduleExactAlarms()
            if (exactAllowed) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerTime,
                    pendingIntent
                )
            } else {
                // 未授予精确闹钟权限：退化为不精确闹钟，系统会尽量在相近时间触发
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerTime,
                    pendingIntent
                )
            }

            activeAlarms[schedule.id] = pendingIntent
        }.onFailure {
            WeLogger.e(TAG, "failed to set exact alarm for schedule ${schedule.id}", it)
            // 最后兜底：精确闹钟被拒绝时再尝试一次不精确闹钟
            runCatching {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerTime,
                    pendingIntent
                )
                activeAlarms[schedule.id] = pendingIntent
            }.onFailure { e2 ->
                WeLogger.e(TAG, "fallback alarm also failed for ${schedule.id}", e2)
            }
        }
    }

    /**
     * 进程内准点定时器：微信进程存活时按 nextSendTime 用 delay 触发，
     * 与 AlarmManager 互为冗余（配合 handleScheduleTrigger 的时间守卫去重，不会重复发送）。
     */
    private fun scheduleInProcess(schedule: ScheduleConfig) {
        timerJobs.remove(schedule.id)?.cancel()
        val next = schedule.nextSendTime
        val delayMs = next - System.currentTimeMillis()
        if (delayMs <= 0) return
        val job = CoroutineScope(Dispatchers.IO).launch {
            try {
                delay(delayMs)
                handleScheduleTrigger(schedule.id)
            } catch (e: CancellationException) {
                // 任务被取消（停用/删除/重设闹钟）
            } catch (e: Throwable) {
                WeLogger.e(TAG, "in-process timer failed for ${schedule.id}", e)
            }
        }
        timerJobs[schedule.id] = job
    }

    private const val CATCH_UP_WINDOW_MS = 15 * 60 * 1000L
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    private fun todayTargetMillis(schedule: ScheduleConfig): Long =
        java.time.LocalDateTime.now()
            .with(LocalTime.of(schedule.hour, schedule.minute))
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    /**
     * 下一次触发时刻（仅用于启用/注册任务时，允许 15 分钟错过补发）：
     * 今天目标已过且在补发窗口内 → 立即补发；否则取 [calculateNextOccurrence]。
     */
    private fun calculateNextTriggerTime(schedule: ScheduleConfig): Long {
        val now = System.currentTimeMillis()
        val todayTarget = todayTargetMillis(schedule)
        if (todayTarget > now) return todayTarget
        if (!schedule.repeatDaily) return -1L
        // 错过不久（15分钟内）视为“上次未发”，立即补发一次
        return if (now - todayTarget < CATCH_UP_WINDOW_MS) now + 2000L
        else calculateNextOccurrence(schedule)
    }

    /**
     * 严格取下一次自然触发时刻：今天目标已过则取明天同一时间。
     * 发送完成后的重排必须走这里，绝不能再进补发窗口，
     * 否则每次发送后 2 秒又触发一次，形成无限重发循环。
     */
    private fun calculateNextOccurrence(schedule: ScheduleConfig): Long {
        if (!schedule.repeatDaily) return -1L
        val todayTarget = todayTargetMillis(schedule)
        return if (todayTarget > System.currentTimeMillis()) todayTarget
        else todayTarget + DAY_MS
    }

    private suspend fun handleScheduleTrigger(scheduleId: String) {
        val schedule = schedules.find { it.id == scheduleId } ?: return

        if (!schedule.enabled) return

        // 时间守卫：进程内定时器与闹钟可能先后触发，只允许到点后执行，避免重复发送
        val nowMs = System.currentTimeMillis()
        if (schedule.nextSendTime > 0 && nowMs < schedule.nextSendTime - 2000) {
            WeLogger.i(TAG, "trigger for ${schedule.id} fired too early, skipping (next=${schedule.nextSendTime}, now=$nowMs)")
            return
        }

        // 同刻占位去重：同一触发时刻（闹钟+进程内定时器双源）只处理一次
        val slot = schedule.nextSendTime
        if (firedSlots.putIfAbsent("${schedule.id}#$slot", true) != null) {
            WeLogger.i(TAG, "duplicate trigger for ${schedule.id} at slot $slot, skipping")
            return
        }
        WeLogger.i(TAG, "scheduled trigger fired for ${schedule.id} (next=${schedule.nextSendTime}, now=$nowMs)")

        // 发送前先把每日任务的 nextSendTime 推进到下一个自然日并落库：
        // 迟到/重复的同刻触发会被上面的时间守卫直接拦截，确保同一时间窗内只发送一次
        if (!schedule.oneTimeOnly && schedule.repeatDaily) {
            schedule.nextSendTime = calculateNextOccurrence(schedule)
            updateSchedule(schedule)
        }

        runCatching {
            if (schedule.segments.isNotEmpty()) {
                schedule.segments.forEachIndexed { index, segment ->
                    sendSegment(schedule.talker, segment)
                    if (index < schedule.segments.size - 1) {
                        delay(500)
                    }
                }
            } else {
                sendLegacySingle(schedule)
            }

            WeLogger.i(TAG, "scheduled message sent to ${schedule.talker}")
        }.onFailure {
            WeLogger.e(TAG, "failed to send scheduled message", it)
        }

        if (schedule.oneTimeOnly) {
            schedule.enabled = false
            updateSchedule(schedule)
            cancelAlarm(schedule)
        } else if (schedule.repeatDaily) {
            // 发送完成后的重排严格取下一个自然日，不进补发窗口（补发仅限启用/注册时的错过场景）
            scheduleAlarm(schedule, allowCatchUp = false)
        }
    }

    private fun sendSegment(talker: String, segment: MessageSegment) {
        when (segment.type) {
            MessageType.TEXT -> {
                if (segment.content.isNotBlank()) {
                    WeMessageApi.sendText(talker, segment.content)
                }
            }
            MessageType.LINK -> {
                if (segment.content.isNotBlank()) {
                    WeMessageApi.sendText(talker, segment.content)
                }
            }
            MessageType.IMAGE -> {
                if (segment.filePath.isNotBlank()) {
                    WeMessageApi.sendImage(talker, segment.filePath)
                }
            }
            MessageType.VOICE -> {
                if (segment.filePath.isNotBlank()) {
                    WeMessageApi.sendVoice(talker, segment.filePath, segment.duration)
                }
            }
            MessageType.VIDEO -> {
                if (segment.filePath.isNotBlank()) {
                    WeMessageApi.sendVideo(talker, segment.filePath)
                }
            }
            MessageType.FILE -> {
                if (segment.filePath.isNotBlank()) {
                    val fileName = segment.filePath.substringAfterLast('/')
                    WeMessageApi.sendFile(talker, segment.filePath, fileName)
                }
            }
        }
    }

    private fun sendLegacySingle(schedule: ScheduleConfig) {
        when (schedule.messageType) {
            MessageType.TEXT -> {
                WeMessageApi.sendText(schedule.talker, schedule.content)
            }
            MessageType.LINK -> {
                WeMessageApi.sendText(schedule.talker, schedule.content)
            }
            MessageType.IMAGE -> {
                if (schedule.filePath.isNotBlank()) {
                    WeMessageApi.sendImage(schedule.talker, schedule.filePath)
                }
            }
            MessageType.VOICE -> {
                if (schedule.filePath.isNotBlank()) {
                    WeMessageApi.sendVoice(schedule.talker, schedule.filePath, schedule.duration)
                }
            }
            MessageType.VIDEO -> {
                if (schedule.filePath.isNotBlank()) {
                    WeMessageApi.sendVideo(schedule.talker, schedule.filePath)
                }
            }
            MessageType.FILE -> {
                if (schedule.filePath.isNotBlank()) {
                    val fileName = schedule.filePath.substringAfterLast('/')
                    WeMessageApi.sendFile(schedule.talker, schedule.filePath, fileName)
                }
            }
        }
    }

    private fun cancelAlarm(schedule: ScheduleConfig) {
        timerJobs.remove(schedule.id)?.cancel()
        val pi = activeAlarms.remove(schedule.id) ?: return
        pi.cancel()
        runCatching {
            val am = HostInfo.application.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(pi)
        }.onFailure { WeLogger.w(TAG, "cancel alarm failed for ${schedule.id}", it) }
    }

    private fun addSchedule(schedule: ScheduleConfig) {
        schedules = schedules + schedule
        if (schedule.enabled) {
            scheduleAlarm(schedule)
        }
    }

    private fun updateSchedule(schedule: ScheduleConfig) {
        schedules = schedules.map { if (it.id == schedule.id) schedule else it }
    }

    private fun deleteSchedule(schedule: ScheduleConfig) {
        cancelAlarm(schedule)
        schedules = schedules.filter { it.id != schedule.id }
    }

    /** 任务列表的行内摘要：按类型聚合成「图片×45」「文本+图片×2」，不再逐个拼「图片+图片+…」。 */
    private fun segmentsSummary(segments: List<MessageSegment>): String {
        if (segments.isEmpty()) return ""
        val counts = LinkedHashMap<String, Int>()
        segments.forEach { seg ->
            val key = seg.type.description
            counts[key] = (counts[key] ?: 0) + 1
        }
        val typesStr = counts.entries.joinToString("+") { (key, count) ->
            if (count > 1) "${key}×$count" else key
        }
        return "${segments.size}段消息: $typesStr"
    }

    private fun MessageSegment.summary(): String {
        return when (type) {
            MessageType.TEXT -> "文本: ${content.take(20)}"
            MessageType.LINK -> "链接: ${content.take(20)}"
            MessageType.IMAGE -> "图片: ${filePath.substringAfterLast('/').take(20)}"
            MessageType.VOICE -> "语音: ${duration}ms"
            MessageType.VIDEO -> "视频: ${filePath.substringAfterLast('/').take(20)}"
            MessageType.FILE -> "文件: ${filePath.substringAfterLast('/').take(20)}"
        }
    }

    /**
     * 通过 TransparentActivity 拉起系统文件选择器，把选中的 Uri 内容拷贝到 moduleCache
     * 并把本地路径回调给调用方。IMAGE/VIDEO 走 PickVisualMedia，VOICE/FILE 走 OpenDocument。
     */
    /**
     * 通过 TransparentActivity 拉起系统文件选择器，把选中的 Uri 内容拷贝到 moduleCache
     * 并把本地路径回调给调用方。
     *
     * 图片 / 视频支持**一次多选**（上限取系统相册允许的最大值，通常 100）：巡检类任务常常要在同一时间
     * 往群里一口气发十几张图，逐个添加太费事。语音 / 普通文件仍为单选。
     */
    private fun pickMediaFiles(
        type: MessageType,
        onPicked: (List<String>) -> Unit
    ) {
        TransparentActivity.launch(HostInfo.application) {
            if (type == MessageType.IMAGE || type == MessageType.VIDEO) {
                val launcher = registerForActivityResult(
                    ActivityResultContracts.PickMultipleVisualMedia()
                ) { uris ->
                    finish()
                    if (uris.isNullOrEmpty()) return@registerForActivityResult
                    // 逐个拷进 moduleCache：系统给的 Uri 只是临时授权，任务要等定时触发后才发送，
                    // 必须先把内容落到自己的目录里，否则到点时读不到。
                    val paths = uris.mapNotNull { copyUriToCache(it, type) }
                    if (paths.isNotEmpty()) onPicked(paths)
                }
                val visualMediaType = if (type == MessageType.IMAGE) {
                    ActivityResultContracts.PickVisualMedia.ImageOnly
                } else {
                    ActivityResultContracts.PickVisualMedia.VideoOnly
                }
                launcher.launch(PickVisualMediaRequest(visualMediaType))
            } else {
                val mimeTypes = when (type) {
                    MessageType.VOICE -> arrayOf("audio/*")
                    else -> arrayOf("*/*")
                }
                val launcher = registerForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri ->
                    finish()
                    if (uri == null) return@registerForActivityResult
                    copyUriToCache(uri, type)?.let { onPicked(listOf(it)) }
                }
                launcher.launch(mimeTypes)
            }
        }
    }

    private fun FragmentActivity.copyUriToCache(uri: Uri, type: MessageType): String? {
        return try {
            val resolver = contentResolver
            val displayName = resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: "picked_${System.currentTimeMillis()}"
            val safeName = displayName.ifBlank { "picked_${System.currentTimeMillis()}" }
            val destFile = KnownPaths.moduleCache.resolve("sched_${System.currentTimeMillis()}_$safeName")
            resolver.openInputStream(uri)?.use { input ->
                Files.copy(input, destFile, StandardCopyOption.REPLACE_EXISTING)
            } ?: run {
                WeLogger.e(TAG, "copyUriToCache: openInputStream returned null for $uri")
                return null
            }
            WeLogger.i(TAG, "picked media file cached: ${destFile.absolutePathString()}")
            destFile.absolutePathString()
        } catch (e: Exception) {
            WeLogger.e(TAG, "copyUriToCache failed for type=$type uri=$uri", e)
            null
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            // 弹窗内部还有子面板（选联系人/选消息段类型/图片管理/图片预览）：
            // 统一扩成整屏，子面板用带遮罩的覆盖层渲染，才能阻断对下层卡片的点击，
            // 避免之前几层 AlertDialogContent 直接叠在同一个 Box 里「融成一块」。
            RequestFullScreenDialog()

            var showAddDialog by remember { mutableStateOf(false) }
            var showEditDialog by remember { mutableStateOf(false) }
            var editingSchedule by remember { mutableStateOf<ScheduleConfig?>(null) }
            var scheduleList by remember { mutableStateOf(runCatching { schedules }.getOrDefault(emptyList())) }

            if (showAddDialog) {
                ScheduleEditorDialog(
                    onDismiss = { showAddDialog = false },
                    onSave = { schedule ->
                        addSchedule(schedule)
                        scheduleList = runCatching { schedules }.getOrDefault(scheduleList)
                        showToast("定时任务已添加")
                        showAddDialog = false
                    }
                )
            } else if (showEditDialog && editingSchedule != null) {
                val editing = editingSchedule!!
                ScheduleEditorDialog(
                    onDismiss = {
                        showEditDialog = false
                        editingSchedule = null
                    },
                    onSave = { schedule ->
                        updateSchedule(schedule)
                        // 编辑后重新计算并设置闹钟（时间可能已变更）
                        if (schedule.enabled) scheduleAlarm(schedule)
                        scheduleList = runCatching { schedules }.getOrDefault(scheduleList)
                        showToast("定时任务已更新")
                        showEditDialog = false
                        editingSchedule = null
                    },
                    onDelete = {
                        deleteSchedule(editing)
                        scheduleList = runCatching { schedules }.getOrDefault(scheduleList)
                        showToast("定时任务已删除")
                        showEditDialog = false
                        editingSchedule = null
                    },
                    existing = editing
                )
            } else {
                AlertDialogContent(
                    title = { Text("定时发送消息") },
                    text = {
                        DefaultColumn(scrollable = true) {
                            if (scheduleList.isEmpty()) {
                                Text(
                                    "还没有定时任务，点击下方按钮添加",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 16.dp)
                                )
                            } else {
                                scheduleList.forEach { schedule ->
                                    ListItem(
                                        modifier = Modifier.clickable {
                                            editingSchedule = schedule
                                            showEditDialog = true
                                        },
                                        headlineContent = { Text(schedule.talkerName.ifBlank { schedule.talker }) },
                                        supportingContent = {
                                            val summary = if (schedule.segments.isNotEmpty()) {
                                                segmentsSummary(schedule.segments)
                                            } else {
                                                schedule.messageType.description
                                            }
                                            Text(
                                                "${schedule.hour.toString().padStart(2, '0')}:${schedule.minute.toString().padStart(2, '0')} " +
                                                        "${if (schedule.repeatDaily) "每天" else "单次"} $summary"
                                            )
                                        },
                                        trailingContent = {
                                            Switch(
                                                checked = schedule.enabled,
                                                onCheckedChange = { enabled ->
                                                    val updated = schedule.copy(enabled = enabled)
                                                    // 先更新 Compose 状态让开关立刻响应，再落库/处理闹钟
                                                    scheduleList = scheduleList.map {
                                                        if (it.id == updated.id) updated else it
                                                    }
                                                    if (enabled) {
                                                        scheduleAlarm(updated)
                                                    } else {
                                                        cancelAlarm(updated)
                                                    }
                                                    updateSchedule(updated)
                                                }
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    },
                    dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
                    confirmButton = {
                        Button(onClick = { showAddDialog = true }) { Text("添加任务") }
                    }
                )
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ScheduleEditorDialog(
        onDismiss: () -> Unit,
        onSave: (ScheduleConfig) -> Unit,
        onDelete: (() -> Unit)? = null,
        existing: ScheduleConfig? = null
    ) {
        val isEditing = existing != null

        // 联系人（含备注）在 IO 线程加载，避免打开编辑弹窗时在主线程查数据库造成卡顿
        var contacts by remember { mutableStateOf<List<IWeContact>>(emptyList()) }
        var contactsLoaded by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val loaded: List<IWeContact> = withContext(Dispatchers.IO) {
                runCatching {
                    val friends: List<IWeContact> = WeDatabaseApi.getFriends()
                    val groups: List<IWeContact> = WeDatabaseApi.getGroups()
                    friends + groups
                }.onFailure {
                    WeLogger.e(TAG, "failed to load contacts for schedule editor", it)
                }.getOrDefault(emptyList())
            }
            contacts = loaded
            contactsLoaded = true
        }

        var selectedTalker by remember { mutableStateOf(existing?.talker ?: "") }
        var selectedTalkerName by remember { mutableStateOf(existing?.talkerName ?: "") }
        var segments by remember {
            mutableStateOf(
                existing?.let {
                    if (it.segments.isNotEmpty()) {
                        it.segments
                    } else if (it.content.isNotBlank() || it.filePath.isNotBlank()) {
                        listOf(
                            MessageSegment(
                                type = it.messageType,
                                content = it.content,
                                filePath = it.filePath,
                                duration = it.duration
                            )
                        )
                    } else {
                        emptyList()
                    }
                } ?: emptyList()
            )
        }
        val timePickerState = rememberTimePickerState(
            initialHour = existing?.hour ?: 9,
            initialMinute = existing?.minute ?: 0,
            is24Hour = true
        )
        var repeatDaily by remember { mutableStateOf(existing?.repeatDaily ?: true) }
        var enabled by remember { mutableStateOf(existing?.enabled ?: true) }
        var showTalkerSelector by remember { mutableStateOf(false) }
        var showSegmentTypeDialog by remember { mutableStateOf(false) }
        var pendingSegmentType by remember { mutableStateOf<MessageType?>(null) }
        var showSegmentEditDialog by remember { mutableStateOf(false) }
        var showImageManager by remember { mutableStateOf(false) }
        var previewImageIndex by remember { mutableStateOf<Int?>(null) }
        var showDeleteConfirm by remember { mutableStateOf(false) }

        var tempContent by remember { mutableStateOf("") }
        var tempFilePath by remember { mutableStateOf("") }
        var tempDuration by remember { mutableStateOf("0") }

        // 已有任务保存的可能是旧昵称：联系人加载完成后刷新为最新显示名（含备注）
        LaunchedEffect(contacts, selectedTalker) {
            if (selectedTalker.isNotBlank() && contacts.isNotEmpty()) {
                contacts.firstOrNull { it.wxId == selectedTalker }?.let { c ->
                    if (c.displayName.isNotBlank() && c.displayName != selectedTalkerName) {
                        selectedTalkerName = c.displayName
                    }
                }
            }
        }

        AlertDialogContent(
            title = { Text(if (isEditing) "编辑定时任务" else "添加定时任务") },
            text = {
                DefaultColumn(scrollable = true) {
                    if (isEditing && onDelete != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { showDeleteConfirm = true }) {
                                Text("删除这个任务", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }

                    ListItem(
                        modifier = Modifier.clickable { showTalkerSelector = true },
                        headlineContent = {
                            Text(if (selectedTalkerName.isNotBlank()) selectedTalkerName else "选择发送对象")
                        },
                        supportingContent = {
                            Text(selectedTalker.ifBlank { "点击选择好友或群聊（支持按备注搜索）" })
                        }
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    val imageSegments = segments.mapIndexedNotNull { index, segment ->
                        if (segment.type == MessageType.IMAGE) index to segment else null
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "消息段列表（${segments.size}）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (imageSegments.isNotEmpty()) {
                            TextButton(onClick = { showImageManager = true }) {
                                Text("管理图片（${imageSegments.size}）")
                            }
                        }
                    }

                    if (segments.isEmpty()) {
                        Text(
                            "还没有消息段，点击下方按钮添加",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    } else {
                        segments.forEachIndexed { index, segment ->
                            ListItem(
                                modifier = if (segment.type == MessageType.IMAGE) {
                                    Modifier.clickable { previewImageIndex = index }
                                } else {
                                    Modifier
                                },
                                leadingContent = if (segment.type == MessageType.IMAGE) {
                                    {
                                        SegmentThumbnail(
                                            path = segment.filePath,
                                            modifier = Modifier
                                                .size(56.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                        )
                                    }
                                } else {
                                    null
                                },
                                headlineContent = { Text(segment.summary()) },
                                supportingContent = { Text("第${index + 1}段 - ${segment.type.description}") },
                                trailingContent = {
                                    TextButton(onClick = {
                                        segments = segments.toMutableList().also { it.removeAt(index) }
                                    }) { Text("删除") }
                                }
                            )
                        }
                    }

                    Button(
                        onClick = { showSegmentTypeDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("+ 添加消息段") }

                    Spacer(modifier = Modifier.height(12.dp))
                    Text("发送时间", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                    TimePicker(state = timePickerState)

                    ListItem(
                        modifier = Modifier.clickable { repeatDaily = !repeatDaily },
                        trailingContent = { Switch(checked = repeatDaily, onCheckedChange = null) },
                        headlineContent = { Text("每天重复") },
                        supportingContent = { Text(if (repeatDaily) "每天同一时间发送" else "仅发送一次") }
                    )

                    ListItem(
                        modifier = Modifier.clickable { enabled = !enabled },
                        trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
                        headlineContent = { Text("启用") },
                        supportingContent = { Text(if (enabled) "任务将在指定时间执行" else "任务不会执行") }
                    )

                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
            confirmButton = {
                Button(onClick = {
                    val h = timePickerState.hour
                    val m = timePickerState.minute

                    if (selectedTalker.isBlank()) {
                        showToast("请选择发送对象")
                        return@Button
                    }

                    if (segments.isEmpty()) {
                        showToast("请至少添加一个消息段")
                        return@Button
                    }

                    segments.forEachIndexed { index, segment ->
                        val valid = when (segment.type) {
                            MessageType.TEXT, MessageType.LINK -> segment.content.isNotBlank()
                            MessageType.IMAGE, MessageType.VOICE,
                            MessageType.VIDEO, MessageType.FILE -> segment.filePath.isNotBlank()
                        }
                        if (!valid) {
                            showToast("第${index + 1}段消息内容无效")
                            return@Button
                        }
                    }

                    val schedule = ScheduleConfig(
                        id = existing?.id ?: "${System.currentTimeMillis()}",
                        talker = selectedTalker,
                        talkerName = selectedTalkerName,
                        messageType = existing?.messageType ?: MessageType.TEXT,
                        content = existing?.content ?: "",
                        filePath = existing?.filePath ?: "",
                        duration = existing?.duration ?: 0,
                        hour = h,
                        minute = m,
                        repeatDaily = repeatDaily,
                        enabled = enabled,
                        oneTimeOnly = !repeatDaily,
                        segments = segments
                    )

                    onSave(schedule)
                }) { Text(if (isEditing) "保存" else "添加") }
            }
        )

        if (showTalkerSelector) {
            ModalScrim(fillHeight = true, onDismiss = { showTalkerSelector = false }) {
                if (contactsLoaded) {
                    SingleContactSelector(
                        title = "选择发送对象",
                        contacts = contacts,
                        initialSelectedWxId = selectedTalker.ifBlank { null },
                        fullScreen = true,
                        onDismiss = { showTalkerSelector = false },
                        onConfirm = { wxId ->
                            selectedTalker = wxId
                            selectedTalkerName = contacts.firstOrNull { it.wxId == wxId }?.displayName ?: wxId
                            showTalkerSelector = false
                        }
                    )
                } else {
                    AlertDialogContent(
                        title = { Text("选择发送对象") },
                        text = {
                            Text(
                                "正在加载联系人…",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        },
                        dismissButton = { TextButton(onClick = { showTalkerSelector = false }) { Text("取消") } },
                        confirmButton = {}
                    )
                }
            }
        }

        if (showSegmentTypeDialog) {
            ModalScrim(onDismiss = { showSegmentTypeDialog = false }) {
                AlertDialogContent(
                    title = { Text("选择消息段类型") },
                    text = {
                        DefaultColumn {
                            MessageType.values().forEach { type ->
                                ListItem(
                                    modifier = Modifier.clickable {
                                        pendingSegmentType = type
                                        tempContent = ""
                                        tempFilePath = ""
                                        tempDuration = "0"
                                        showSegmentTypeDialog = false
                                        showSegmentEditDialog = true
                                    },
                                    headlineContent = { Text(type.description) }
                                )
                            }
                        }
                    },
                    dismissButton = { TextButton(onClick = { showSegmentTypeDialog = false }) { Text("取消") } },
                    confirmButton = {}
                )
            }
        }

        val segmentType = pendingSegmentType
        if (showSegmentEditDialog && segmentType != null) {
            ModalScrim(onDismiss = {
                showSegmentEditDialog = false
                pendingSegmentType = null
            }) {
                AlertDialogContent(
                    title = { Text("添加${segmentType.description}消息段") },
                    text = {
                        DefaultColumn {
                            when (segmentType) {
                                MessageType.TEXT -> {
                                    OutlinedTextField(
                                        value = tempContent,
                                        onValueChange = { tempContent = it },
                                        label = { Text("消息内容") },
                                        modifier = Modifier.fillMaxWidth(),
                                        minLines = 3
                                    )
                                }
                                MessageType.LINK -> {
                                    OutlinedTextField(
                                        value = tempContent,
                                        onValueChange = { tempContent = it },
                                        label = { Text("链接URL") },
                                        modifier = Modifier.fillMaxWidth(),
                                        minLines = 2
                                    )
                                }
                                MessageType.VOICE -> {
                                    Button(
                                        onClick = {
                                            pickMediaFiles(segmentType) { paths ->
                                                paths.firstOrNull()?.let { tempFilePath = it }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("选择语音文件") }
                                    if (tempFilePath.isNotBlank()) {
                                        Text(
                                            "已选: ${tempFilePath.substringAfterLast('/')}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedTextField(
                                        value = tempDuration,
                                        onValueChange = { tempDuration = it.filter { c -> c.isDigit() } },
                                        label = { Text("语音时长（毫秒）") },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                MessageType.IMAGE, MessageType.VIDEO -> {
                                    Text(
                                        "可一次选择多张${segmentType.description}，选完自动加入消息段列表；" +
                                            "同一任务的多个消息段会在设定时间按顺序连续发送（可用来一次发多条巡检图）。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Button(
                                        onClick = {
                                            pickMediaFiles(segmentType) { paths ->
                                                if (paths.isNotEmpty()) {
                                                    segments = segments + paths.map { path ->
                                                        MessageSegment(type = segmentType, filePath = path)
                                                    }
                                                    runCatching {
                                                        android.widget.Toast.makeText(
                                                            HostInfo.application,
                                                            "已添加 ${paths.size} 个${segmentType.description}消息段",
                                                            android.widget.Toast.LENGTH_SHORT
                                                        ).show()
                                                    }
                                                    showSegmentEditDialog = false
                                                    pendingSegmentType = null
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("选择${segmentType.description}（可多选）") }
                                }
                                MessageType.FILE -> {
                                    Button(
                                        onClick = {
                                            pickMediaFiles(segmentType) { paths ->
                                                paths.firstOrNull()?.let { tempFilePath = it }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("选择文件") }
                                    if (tempFilePath.isNotBlank()) {
                                        Text(
                                            "已选: ${tempFilePath.substringAfterLast('/')}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            showSegmentEditDialog = false
                            pendingSegmentType = null
                        }) { Text("取消") }
                    },
                    confirmButton = {
                        if (segmentType == MessageType.IMAGE || segmentType == MessageType.VIDEO) {
                            // 图片 / 视频在选择时已经直接写入 segments，这里只留一个关闭入口，
                            // 避免再点「添加」加出一个空文件段的脏数据。
                            TextButton(onClick = {
                                showSegmentEditDialog = false
                                pendingSegmentType = null
                            }) { Text("完成") }
                        } else {
                            Button(onClick = {
                                val newSegment = MessageSegment(
                                    type = segmentType,
                                    content = tempContent,
                                    filePath = tempFilePath,
                                    duration = tempDuration.toIntOrNull() ?: 0
                                )
                                segments = segments + newSegment
                                showSegmentEditDialog = false
                                pendingSegmentType = null
                            }) { Text("添加") }
                        }
                    }
                )
            }
        }

        if (showImageManager) {
            val imageEntries = segments.mapIndexedNotNull { index, segment ->
                if (segment.type == MessageType.IMAGE) index to segment else null
            }
            ModalScrim(onDismiss = { showImageManager = false }) {
                AlertDialogContent(
                    title = { Text("图片管理（${imageEntries.size} 张）") },
                    text = {
                        if (imageEntries.isEmpty()) {
                            Text(
                                "当前任务没有图片，可在「添加消息段」里选择图片",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 360.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(imageEntries, key = { it.first }) { (segIndex, seg) ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(104.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                previewImageIndex = segIndex
                                                showImageManager = false
                                            }
                                    ) {
                                        SegmentThumbnail(
                                            path = seg.filePath,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(4.dp)
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.55f))
                                                .clickable {
                                                    segments = segments.toMutableList().also {
                                                        if (segIndex in it.indices) it.removeAt(segIndex)
                                                    }
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                "×",
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    dismissButton = { TextButton(onClick = { showImageManager = false }) { Text("关闭") } },
                    confirmButton = {}
                )
            }
        }

        val previewIdx = previewImageIndex
        if (previewIdx != null) {
            val previewSegment = segments.getOrNull(previewIdx)
            if (previewSegment == null || previewSegment.type != MessageType.IMAGE) {
                LaunchedEffect(previewIdx) { previewImageIndex = null }
            } else {
                val imageIndices = segments.mapIndexedNotNull { index, segment ->
                    if (segment.type == MessageType.IMAGE) index else null
                }
                val position = imageIndices.indexOf(previewIdx)
                val previewBitmap = rememberSegmentBitmap(previewSegment.filePath, 1400)
                ModalScrim(onDismiss = { previewImageIndex = null }) {
                    AlertDialogContent(
                        title = { Text("图片预览") },
                        text = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "第 ${position + 1} / ${imageIndices.size} 张 · ${previewSegment.filePath.substringAfterLast('/').ifBlank { "图片" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (previewBitmap != null) {
                                    Image(
                                        bitmap = previewBitmap,
                                        contentDescription = "图片预览",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 300.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(160.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            if (previewSegment.filePath.isBlank()) "未选择图片" else "图片加载失败",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(
                                        onClick = {
                                            val prevPos = position - 1
                                            if (prevPos in imageIndices.indices) previewImageIndex = imageIndices[prevPos]
                                        },
                                        enabled = position > 0
                                    ) { Text("上一张") }
                                    TextButton(
                                        onClick = {
                                            val nextPos = position + 1
                                            if (nextPos in imageIndices.indices) previewImageIndex = imageIndices[nextPos]
                                        },
                                        enabled = position in 0 until imageIndices.size - 1
                                    ) { Text("下一张") }
                                }
                            }
                        },
                        dismissButton = { TextButton(onClick = { previewImageIndex = null }) { Text("关闭") } },
                        confirmButton = {
                            Button(onClick = {
                                val removedPos = position
                                segments = segments.toMutableList().also {
                                    if (previewIdx in it.indices) it.removeAt(previewIdx)
                                }
                                val remainingImages = segments.mapIndexedNotNull { index, segment ->
                                    if (segment.type == MessageType.IMAGE) index else null
                                }
                                previewImageIndex = if (remainingImages.isEmpty()) {
                                    null
                                } else {
                                    remainingImages[removedPos.coerceIn(0, remainingImages.size - 1)]
                                }
                            }) { Text("删除这张") }
                        }
                    )
                }
            }
        }

        if (showDeleteConfirm && onDelete != null) {
            ModalScrim(onDismiss = { showDeleteConfirm = false }) {
                AlertDialogContent(
                    title = { Text("删除定时任务") },
                    text = {
                        Text(
                            "确定删除「${selectedTalkerName.ifBlank { selectedTalker }.ifBlank { "该任务" }}」的定时任务吗？",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") } },
                    confirmButton = {
                        Button(onClick = {
                            showDeleteConfirm = false
                            onDelete?.invoke()
                        }) { Text("删除") }
                    }
                )
            }
        }
    }

    /**
     * 覆盖层：铺满当前弹窗的暗色遮罩 + 居中内容卡片。
     *
     * 之前子面板和主面板都直接平铺在 showComposeDialog 的 Box 里，两个 AlertDialogContent 叠在一起、
     * 还能点到下层控件（编辑任务时点时间选择器/旧页面有反应），这里用一个铺满屏幕的遮罩把下层
     * 点击全部吃掉，同时让子面板作为独立的一层居中显示。
     */
    @Composable
    private fun ModalScrim(
        fillHeight: Boolean = false,
        onDismiss: (() -> Unit)? = null,
        content: @Composable () -> Unit
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDismiss?.invoke() }
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = (if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
            ) {
                content()
            }
        }
    }

    @Composable
    private fun SegmentThumbnail(path: String, modifier: Modifier = Modifier) {
        val bitmap = rememberSegmentBitmap(path, 192)
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "图片",
                contentScale = ContentScale.Crop,
                modifier = modifier
            )
        } else {
            Box(
                modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "图片",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    @Composable
    private fun rememberSegmentBitmap(path: String, maxSize: Int): ImageBitmap? {
        val bitmap by produceState<ImageBitmap?>(initialValue = null, path, maxSize) {
            value = withContext(Dispatchers.IO) {
                loadDownsampledBitmap(path, maxSize)?.asImageBitmap()
            }
        }
        return bitmap
    }

    private val scheduleThumbCache = ConcurrentHashMap<String, android.graphics.Bitmap>()

    private fun loadDownsampledBitmap(path: String, maxSize: Int): android.graphics.Bitmap? {
        if (path.isBlank()) return null
        val cacheKey = "$path#$maxSize"
        scheduleThumbCache[cacheKey]?.let { return it }
        return try {
            val file = java.io.File(path)
            if (!file.isFile || file.length() <= 0L) return null
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxSize * 2 || bounds.outHeight / sample > maxSize * 2) {
                sample *= 2
            }
            val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = android.graphics.BitmapFactory.decodeFile(path, options) ?: return null
            if (scheduleThumbCache.size < 240) scheduleThumbCache[cacheKey] = bitmap
            bitmap
        } catch (e: Throwable) {
            WeLogger.w(TAG, "load thumbnail failed: $path", e)
            null
        }
    }

    @Composable
    private fun Spacer(modifier: Modifier) {
        androidx.compose.foundation.layout.Spacer(modifier)
    }
}
