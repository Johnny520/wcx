package h.Hchat.ui.miuix

import android.app.Activity
import android.graphics.BitmapFactory
import android.provider.DocumentsContract
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.hooks.items.voicepanel.VoicePack
import h.Hchat.hooks.items.voicepanel.VoicePanelLibrary
import h.Hchat.ui.miuix.AudioTransformSettingsPage.formatAudioTransformTime
import h.Hchat.utils.HLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

private enum class PackPage(val depth: Int) { LIST(0), CREATE(1), CONTENT(1), PACK(2), CLIP(2) }

private enum class BatchAction { DELETE, MOVE }

@Composable
internal fun VoicePackManager(
    activity: Activity,
    library: VoicePanelLibrary,
    initialPackId: String? = null,
    initialClipId: String? = null,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val clipState = rememberLazyListState()
    var packs by remember(library) { mutableStateOf(emptyList<VoicePack>()) }
    var packId by remember(library) { mutableStateOf(initialPackId) }
    var clipId by remember(library) { mutableStateOf(initialClipId) }
    val pack = packs.find { it.id == packId }
    val clip = pack?.clips?.find { it.id == clipId }
    var page by remember(library) { mutableStateOf(when {
        initialClipId != null -> PackPage.CLIP
        initialPackId != null -> PackPage.CONTENT
        else -> PackPage.LIST
    }) }
    var task by remember(library) { mutableStateOf<Job?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var batchAction by remember { mutableStateOf<BatchAction?>(null) }
    var batchMoveTarget by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var selection by remember(library, packId) { mutableStateOf<Set<String>?>(null) }
    val selected = selection.orEmpty()
    val selecting = selection != null

    fun navigate(target: PackPage) {
        confirmDelete = false
        batchAction = null
        message = ""
        page = target
        selection = null
    }

    fun back() {
        when {
            task != null -> task?.cancel()
            batchAction != null -> batchAction = null
            selecting -> navigate(PackPage.CONTENT)
            confirmDelete -> confirmDelete = false
            page == PackPage.LIST -> onBack()
            page == PackPage.CONTENT || page == PackPage.CREATE -> navigate(PackPage.LIST)
            else -> navigate(PackPage.CONTENT)
        }
    }

    suspend fun refresh() {
        packs = withContext(Dispatchers.IO) { library.snapshot().packs }
        val current = packs.find { it.id == packId }
        if (current == null) navigate(PackPage.LIST)
        else if (page == PackPage.CLIP && current.clips.none { it.id == clipId }) navigate(PackPage.CONTENT)
        else if (selecting) {
            selection = selected.intersect(current.clips.map { it.id }.toSet())
            batchAction = null
        }
    }

    fun runTask(block: suspend () -> Unit) {
        if (task != null) return
        message = ""
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                // 取消可能发生在索引已经提交、切回主线程之前。
                if (scope.isActive) withContext(NonCancellable) {
                    runCatching { refresh() }.onFailure { HLog.e("[Hchat:VoicePanel] 刷新语音包失败", it) }
                }
                throw cancelled
            } catch (error: Exception) {
                HLog.e("[Hchat:VoicePanel] 管理语音包失败", error)
                message = error.message?.take(90) ?: "处理失败，请重试"
            } finally {
                task = null
            }
        }
        task = job
        job.start()
    }

    fun update(target: PackPage, edit: () -> Unit) = runTask {
        withContext(Dispatchers.IO) { edit() }
        refresh()
        navigate(target)
    }

    fun export(pack: VoicePack, ids: Set<String>? = null) = runTask {
        val suffix = if (ids == null) ".zip" else "-选中语音.zip"
        val name = pack.name.replace('/', '_') + suffix
        val uri = pickVoiceDocuments(activity, "application/zip", createName = name).firstOrNull() ?: return@runTask
        withContext(Dispatchers.IO) {
            try {
                library.exportPack(pack.id, uri, ids) { ensureActive() }
            } catch (error: Throwable) {
                // 此 URI 由本次 ACTION_CREATE_DOCUMENT 创建，只回收本次写入失败的文件。
                runCatching { DocumentsContract.deleteDocument(activity.contentResolver, uri) }
                    .onFailure { HLog.e("[Hchat:VoicePanel] 清理未完成的语音包导出失败", it) }
                throw error
            }
        }
        selection = null
        Toast.makeText(activity, if (ids == null) "语音包已导出" else "已导出选中语音", Toast.LENGTH_SHORT).show()
    }

    RegisterSettingsBackHandler(::back)
    LaunchedEffect(library) { runTask { refresh() } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(46.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(
                imageVector = NavIcons.Back,
                contentDescription = "返回",
                colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onSurface),
                modifier = Modifier.size(40.dp).clickable { back() }.padding(9.dp)
            )
            val title = when (page) {
                PackPage.LIST -> "我的语音包"
                PackPage.CONTENT -> if (selecting) "已选 ${selected.size} 条" else pack?.name.orEmpty()
                PackPage.CREATE -> "新建语音包"
                PackPage.PACK -> "编辑语音包"
                PackPage.CLIP -> "编辑语音"
            }
            Text(title, Modifier.weight(1f), color = MiuixTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (task != null) {
                PackAction("取消处理") { task?.cancel() }
            } else if (page == PackPage.LIST) {
                PackAction("新建") { navigate(PackPage.CREATE) }
                PackAction("导入包") {
                    runTask {
                        val uri = pickVoiceDocuments(activity, "application/zip").firstOrNull() ?: return@runTask
                        val imported = withContext(Dispatchers.IO) { library.importPack(uri) { ensureActive() } }
                        packId = imported.id
                        refresh()
                        clipState.scrollToItem(0)
                        navigate(PackPage.CONTENT)
                    }
                }
            } else if (page == PackPage.CONTENT && pack != null && selecting) {
                if (batchAction == null) {
                    val all = selected.size == pack.clips.size
                    PackAction(if (all) "取消全选" else "全选") {
                        selection = if (all) emptySet() else pack.clips.map { it.id }.toSet()
                    }
                    PackAction("取消") { back() }
                }
            } else if (page == PackPage.CONTENT && pack != null) {
                if (pack.clips.isNotEmpty()) PackAction("多选") { selection = emptySet() }
                PackAction("编辑") { navigate(PackPage.PACK) }
                PackAction("导入音频") {
                    runTask {
                        val uris = pickVoiceDocuments(activity, "*/*", multiple = true)
                        if (uris.isEmpty()) return@runTask
                        withContext(Dispatchers.IO) {
                            require(uris.size <= 500) { "每次最多导入 500 条语音" }
                            val files = uris.map { uri ->
                                ensureActive()
                                val name = queryDisplayName(activity, uri)?.substringBeforeLast('.') ?: "语音"
                                uri to name
                            }
                            library.addDocuments(pack.id, files) { ensureActive() }
                        }
                        refresh()
                        Toast.makeText(activity, "已导入 ${uris.size} 条语音", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        if (message.isNotBlank()) {
            Text(message, color = MiuixTheme.colorScheme.error, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        SettingsRouteTransition(page, label = "VoicePackManager", depthOf = { it.depth }) { route ->
            val enabled = task == null && route == page
            when (route) {
                PackPage.LIST -> {
                    val rows = packs.map { PackRow(it.id, it.name, "${it.clips.size} 条", cover = it.cover) }
                    SortablePackList(rows, enabled, listState, onClick = {
                        packId = it
                        scope.launch { clipState.scrollToItem(0) }
                        navigate(PackPage.CONTENT)
                    }, onSort = { order -> update(PackPage.LIST) { library.reorder(null, order) } })
                }
                PackPage.CONTENT -> if (pack != null) {
                    val rows = pack.clips.map {
                        PackRow(it.id, it.name, formatAudioTransformTime(it.durationMs), it.pinned,
                            selected = it.id in selected)
                    }
                    Column(Modifier.fillMaxSize()) {
                        if (selecting) {
                            val canAct = enabled && selected.isNotEmpty()
                            if (batchAction == BatchAction.MOVE) {
                                val options = packs.filter { it.id != pack.id }.map { PopupChoice(it.name, it.id) }
                                PopupChoiceRow("移动到语音包", "确认后移动已选语音", options,
                                    batchMoveTarget, { batchMoveTarget = it }, enabled)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically) {
                                when (batchAction) {
                                    BatchAction.DELETE -> {
                                        PackAction("确认删除", canAct, delete = true) {
                                            update(PackPage.CONTENT) { library.removeClips(pack.id, selected) }
                                        }
                                        PackAction("取消", enabled) { back() }
                                    }
                                    BatchAction.MOVE -> {
                                        PackAction("确认移动", canAct && batchMoveTarget.isNotBlank()) {
                                            val target = batchMoveTarget
                                            update(PackPage.CONTENT) { library.moveClips(pack.id, selected, target) }
                                        }
                                        PackAction("取消", enabled) { back() }
                                    }
                                    null -> {
                                        PackAction("导出", canAct) { export(pack, selected) }
                                        PackAction("移动", canAct) {
                                            val target = packs.firstOrNull { it.id != pack.id }
                                            if (target == null) message = "请先创建另一个语音包"
                                            else {
                                                batchMoveTarget = target.id
                                                batchAction = BatchAction.MOVE
                                            }
                                        }
                                        PackAction("删除", canAct, delete = true) { batchAction = BatchAction.DELETE }
                                    }
                                }
                            }
                        }
                        SortablePackList(rows, enabled && batchAction == null, clipState,
                            onClick = {
                                if (selecting) selection = if (it in selected) selected - it else selected + it
                                else {
                                    clipId = it
                                    navigate(PackPage.CLIP)
                                }
                            },
                            onSort = { order -> update(PackPage.CONTENT) { library.reorder(pack.id, order) } },
                            onLongClick = { selection = selected + it },
                            sortable = !selecting,
                            modifier = Modifier.weight(1f))
                    }
                }
                PackPage.CREATE, PackPage.PACK, PackPage.CLIP -> {
                    val editingClip = clip.takeIf { route == PackPage.CLIP }
                    val editingPack = pack.takeIf { route != PackPage.CREATE }
                    if ((route == PackPage.CLIP && editingClip == null) ||
                        (route == PackPage.PACK && pack == null)) {
                        return@SettingsRouteTransition
                    }
                    val current = editingClip?.name ?: editingPack?.name.orEmpty()
                    var name by remember { mutableStateOf(current) }
                    var destination by remember { mutableStateOf(editingPack?.id.orEmpty()) }
                    var pinned by remember { mutableStateOf(editingClip?.pinned == true) }
                    LazyColumn(Modifier.fillMaxSize()) {
                        item {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                PackNameField(name, { name = it }, Modifier.weight(1f))
                                PackAction("保存", enabled && name.isNotBlank()) {
                                    when {
                                        editingPack == null -> runTask {
                                            packId = withContext(Dispatchers.IO) { library.createPack(name).id }
                                            refresh()
                                            clipState.scrollToItem(0)
                                            navigate(PackPage.CONTENT)
                                        }
                                        editingClip == null -> update(PackPage.CONTENT) {
                                            library.renamePack(editingPack.id, name)
                                        }
                                        else -> update(PackPage.CONTENT) {
                                            library.updateClip(editingPack.id, editingClip.id, destination, name, pinned)
                                        }
                                    }
                                }
                            }
                        }
                        if (editingPack == null) return@LazyColumn
                        if (editingClip != null) {
                            item {
                                PopupChoiceRow("所属语音包", "保存后移动至所选语音包",
                                    packs.map { PopupChoice(it.name, it.id) }, destination, { destination = it }, enabled)
                                SwitchRow(pinned, "置顶", "排在普通语音上方", enabled) { pinned = it }
                            }
                        } else {
                            item {
                                Row(Modifier.fillMaxWidth().padding(start = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    editingPack.cover?.let { VoicePackCover(it) }
                                    PackAction("选择封面", enabled) {
                                        runTask {
                                            val uri = pickVoiceDocuments(activity, "image/*").firstOrNull() ?: return@runTask
                                            withContext(Dispatchers.IO) { library.setCover(editingPack.id, uri) }
                                            refresh()
                                        }
                                    }
                                    if (editingPack.cover != null) {
                                        PackAction("移除封面", enabled) {
                                            update(PackPage.PACK) { library.setCover(editingPack.id, null) }
                                        }
                                    }
                                }
                                PackAction("导出语音包 ZIP", enabled) { export(editingPack) }
                            }
                        }
                        if (editingClip != null || packs.size > 1) {
                            item {
                                val label = if (editingClip == null) "语音包及全部语音" else "这条语音"
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    PackAction(if (confirmDelete) "确认删除$label" else "删除$label", enabled, true) {
                                        if (!confirmDelete) confirmDelete = true
                                        else if (editingClip == null) update(PackPage.LIST) { library.removePack(editingPack.id) }
                                        else update(PackPage.CONTENT) { library.removeClip(editingPack.id, editingClip.id) }
                                    }
                                    if (confirmDelete) PackAction("取消") { confirmDelete = false }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PackNameField(name: String, onNameChange: (String) -> Unit, modifier: Modifier) {
    val colors = MiuixTheme.colorScheme
    BasicTextField(
        value = name, onValueChange = { onNameChange(it.take(80)) }, singleLine = true,
        textStyle = TextStyle(color = colors.onSurface, fontSize = 15.sp),
        cursorBrush = SolidColor(colors.primary),
        modifier = modifier.padding(vertical = 12.dp),
        decorationBox = { field ->
            Box {
                if (name.isEmpty()) Text("输入名称", color = colors.onSurfaceVariantSummary, fontSize = 15.sp)
                field()
            }
        }
    )
}

@Composable
private fun PackAction(title: String, enabled: Boolean = true, delete: Boolean = false, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val color = if (delete) colors.error else colors.primary
    Text(title, fontSize = 14.sp, color = if (enabled) color else colors.onSurfaceVariantSummary,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp))
}

@Composable
internal fun VoicePackCover(file: File) {
    val bitmap by produceState<ImageBitmap?>(null, file) {
        value = null
        value = withContext(Dispatchers.IO) { VoicePackCoverCache.load(file) }
    }
    bitmap?.let {
        Image(it, null, contentScale = ContentScale.Crop,
            modifier = Modifier.padding(end = 8.dp).size(30.dp).clip(RoundedCornerShape(7.dp)))
    }
}

private object VoicePackCoverCache {
    private val cache = object : LruCache<String, ImageBitmap>(32) {}

    @Synchronized
    fun load(file: File): ImageBitmap? {
        val key = "${file.path}:${file.lastModified()}:${file.length()}"
        cache.get(key)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = generateSequence(1) { it * 2 }.takeWhile {
            maxOf(bounds.outWidth / it, bounds.outHeight / it) > 72
        }.lastOrNull() ?: 1
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        return bitmap.asImageBitmap().also { cache.put(key, it) }
    }
}

private data class PackRow(
    val id: String,
    val title: String,
    val summary: String,
    val pinned: Boolean = false,
    val cover: File? = null,
    val selected: Boolean = false
)

@Composable
private fun SortablePackList(
    rows: List<PackRow>,
    enabled: Boolean,
    state: LazyListState,
    onClick: (String) -> Unit,
    onSort: (List<String>) -> Unit,
    onLongClick: ((String) -> Unit)? = null,
    sortable: Boolean = true,
    modifier: Modifier = Modifier.fillMaxSize()
) {
    var order by remember(rows) { mutableStateOf(rows) }
    LaunchedEffect(enabled) { if (enabled) order = rows }
    val save by rememberUpdatedState(onSort)
    LazyColumn(modifier, state = state) {
        if (rows.isEmpty()) {
            item { Text("点右上角导入音频，可一次选择多条", color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 13.sp, modifier = Modifier.padding(12.dp)) }
        }
        items(order, key = { it.id }) { row ->
            Row(Modifier.fillMaxWidth().height(52.dp).combinedClickable(enabled = enabled,
                onClick = { onClick(row.id) }, onLongClick = onLongClick?.let { action -> { action(row.id) } }).padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.cover?.let { VoicePackCover(it) }
                if (row.pinned) Image(NavIcons.Pin, "已置顶", Modifier.size(16.dp),
                    colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.primary))
                if (row.selected) Text("✓", color = MiuixTheme.colorScheme.primary)
                Text(row.title, Modifier.weight(1f), color = MiuixTheme.colorScheme.onSurface, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(row.summary, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
                if (sortable) Image(NavIcons.Drag, "长按拖动排序", colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onSurfaceVariantSummary),
                    modifier = Modifier.size(42.dp).pointerInput(row.id, enabled, rows) {
                        if (!enabled) return@pointerInput
                        val step = 52.dp.toPx()
                        var offset = 0f
                        detectDragGesturesAfterLongPress(
                            onDragStart = { offset = 0f },
                            onDragCancel = { order = rows },
                            onDragEnd = { if (order != rows) save(order.map { it.id }) }
                        ) { change, delta ->
                            change.consume()
                            offset += delta.y
                            val direction = if (offset > 0) 1 else -1
                            if (kotlin.math.abs(offset) >= step * 0.55f) {
                                val from = order.indexOf(row)
                                val to = from + direction
                                if (order.getOrNull(to)?.pinned == row.pinned) {
                                    order = order.toMutableList().apply { add(to, removeAt(from)) }
                                    offset -= direction * step
                                } else offset = 0f
                            }
                        }
                    }.padding(10.dp))
            }
        }
    }
}
