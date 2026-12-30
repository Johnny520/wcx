package h.Hchat.ui.miuix

import android.content.SharedPreferences
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.api.media.WeChatFavoriteItem
import h.Hchat.hooks.items.voicepanel.VoiceClip
import h.Hchat.hooks.items.voicepanel.VoiceLibrarySnapshot
import h.Hchat.hooks.items.voicepanel.VoicePack
import h.Hchat.hooks.items.voicepanel.VoicePanelSettings as Settings
import h.Hchat.ui.miuix.AudioTransformSettingsPage.formatAudioTransformTime
import h.Hchat.utils.HLog
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Cut
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Import
import top.yukonga.miuix.kmp.icon.extended.ListView
import top.yukonga.miuix.kmp.icon.extended.Recording
import top.yukonga.miuix.kmp.icon.extended.VolumeUp
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 浏览状态属于当前面板，编辑页和系统选择器返回时继续使用。 */
internal class VoiceBrowserState(val prefs: SharedPreferences, account: String, talker: String) {
    private val rememberTab = prefs.getBoolean(Settings.REMEMBER, true)
    private val conversation = UUID.nameUUIDFromBytes("$account:$talker".toByteArray())
    private val lastPackKey = "pack_$conversation"
    val saveTargetKey = "last_save_" + UUID.nameUUIDFromBytes(account.toByteArray())
    private val initialTab = if (rememberTab) prefs.getInt(Settings.TAB, 0) else 0
    val tabs = SettingsTabsState(listOf("最近", "语音包", "收藏", "本地"), initialTab.coerceIn(0, 3))
    val packScroll = LazyListState()
    var packId by mutableStateOf(if (rememberTab) prefs.getString(lastPackKey, null) else null)
        private set
    var search by mutableStateOf("")
    var choosingTrim by mutableStateOf(false)
    var selecting by mutableStateOf(false)
    var selected by mutableStateOf(emptyList<VoiceClip>())
    val direct = prefs.getBoolean(Settings.DIRECT, false)
    val showTime = prefs.getBoolean(Settings.DURATION, true)
    val showWave = prefs.getBoolean(Settings.WAVEFORM, true)
    val columns = prefs.getInt(Settings.COLUMNS, 3).coerceIn(2, 4)
    val iconsOnly = prefs.getBoolean(Settings.ICON_ONLY, false)
    val tools = VoiceTool.ordered(prefs).filter { it.name !in prefs.getStringSet(Settings.HIDDEN, emptySet()).orEmpty() }
    val layout = prefs.getString(Settings.LAYOUT, "list").orEmpty()
    var favorites by mutableStateOf(emptyList<WeChatFavoriteItem>())
    var moreFavorites by mutableStateOf(true)
    var favoritesLoaded by mutableStateOf(false)

    fun choosePack(id: String) {
        packId = id
        search = ""
        if (rememberTab) prefs.edit().putString(lastPackKey, id).apply()
    }

    fun clearSelection() {
        selecting = false
        selected = emptyList()
    }

    fun select(clip: VoiceClip) {
        selecting = true
        selected = if (selected.any { it.id == clip.id }) selected.filterNot { it.id == clip.id } else selected + clip
    }
}

@Composable
internal fun VoiceBrowser(
    state: VoiceBrowserState,
    snapshot: VoiceLibrarySnapshot,
    local: VoiceClip?,
    draft: String?,
    playback: VoicePlayback,
    onSend: (VoiceClip) -> Unit,
    onTrim: (VoiceClip) -> Unit,
    onFavorite: (WeChatFavoriteItem, FavoriteVoiceAction) -> Unit,
    onTool: (VoiceTool) -> Unit,
    onManage: (String?, String?) -> Unit,
    onSave: (VoiceClip) -> Unit,
    onRemove: (VoiceClip) -> Unit,
    onImportVideo: () -> Unit,
    onBatch: () -> Unit
) {
    val tabs = state.tabs
    val tab = tabs.selectedIndex
    val pack = snapshot.packs.find { it.id == state.packId } ?: snapshot.packs.firstOrNull()
    val clips = when (tab) {
        0 -> snapshot.recent
        1 -> remember(pack, state.search) {
            val keyword = state.search.trim()
            pack?.clips.orEmpty().filter { it.name.contains(keyword, ignoreCase = true) }
        }
        else -> listOfNotNull(local)
    }
    val key = if (tab == 1 && pack != null) "pack_layout_" + pack.id else null
    var layout by remember(key) { mutableStateOf(key?.let { state.prefs.getString(it, null) } ?: state.layout) }
    val scope = rememberCoroutineScope()
    val selecting = state.selecting
    val choosingTrim = state.choosingTrim
    val onAction = if (choosingTrim) onTrim else onSend
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        if (selecting) {
            val visibleIds = remember(clips) { clips.map { it.id }.toSet() }
            val all = clips.isNotEmpty() && state.selected.count { it.id in visibleIds } == clips.size
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PanelAction("取消", state::clearSelection)
                Text("已选 "+state.selected.size+" 条", Modifier.weight(1f))
                PanelAction(if (all) "取消全选" else "全选") {
                    state.selected = if (all) state.selected.filterNot { it.id in visibleIds }
                    else (state.selected + clips).distinctBy { it.id }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsTabRow(tabs, Modifier.weight(1f))
                if (key != null) {
                    VoiceIcon(if (layout == "grid") MiuixIcons.ListView else MiuixIcons.GridView, "切换当前语音包布局") {
                        layout = when (layout) {
                            "list" -> "grid"
                            "grid" -> "compact"
                            else -> "list"
                        }
                        state.prefs.edit().putString(key, layout).apply()
                    }
                }
                if (!choosingTrim) VoiceIcon(NavIcons.Settings, "管理语音包") { onManage(null, null) }
            }
        }
        if (tab == 2) {
            FavoriteVoices(state, playback, Modifier.weight(1f), onFavorite)
        } else {
            val grid = tab == 1 && layout == "grid"
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = tabs.listState,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (tab == 1) {
                    item {
                        LazyRow(state = state.packScroll, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(snapshot.packs, key = { it.id }) { option ->
                                VoicePackChip(option, option.id == pack?.id, !selecting,
                                    onClick = {
                                        if (option.id != pack?.id) {
                                            state.choosePack(option.id)
                                            playback.stop()
                                            scope.launch { tabs.listState.scrollToItem(0) }
                                        }
                                    }, onEdit = { if (!choosingTrim) onManage(option.id, null) })
                            }
                        }
                    }
                    item { SearchBarSurface(state.search, "搜索当前语音包") { state.search = it } }
                }
                if (tab == 3) item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        PanelAction("选择音频") { onTool(VoiceTool.IMPORT) }
                        PanelAction("提取视频音轨", onImportVideo)
                    }
                }
                if (clips.isEmpty()) item {
                    when (tab) {
                        0 -> Hint(if (state.prefs.getBoolean(Settings.RECENT_ENABLED, true)) "暂无最近发送的语音" else "最近使用记录已关闭")
                        1 -> if (state.search.isNotBlank()) Hint("未找到语音")
                            else if (choosingTrim) Hint("当前语音包为空")
                            else if (!selecting) PanelAction("管理语音包与批量导入") { onManage(pack?.id, null) }
                        else -> Hint("选择文件后可试听、裁剪或存入语音包")
                    }
                }
                if (grid) {
                    items(clips.chunked(state.columns), key = { it.first().id }) { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { clip ->
                                VoiceCell(clip, state, playback, Modifier.weight(1f), grid = true, compact = false,
                                    onAction = { onAction(clip) }, onLongClick = { state.select(clip) })
                            }
                            repeat(state.columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                } else {
                    items(clips, key = { it.id }) { clip ->
                        VoiceCell(clip, state, playback, Modifier.fillMaxWidth(), grid = false,
                            compact = layout == "compact", onAction = { onAction(clip) },
                            onLongClick = { if (tab == 1) state.select(clip) else onSave(clip) })
                    }
                }
            }
        }
        val current = playback.active
        if (selecting) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val single = state.selected.singleOrNull()
                if (single != null) {
                    PanelAction("编辑") { onManage(pack?.id, single.id) }
                    PanelAction("裁剪") { onTrim(single) }
                    PanelAction("确认发送", onBatch)
                } else if (state.selected.isNotEmpty()) {
                    PanelAction("按所选顺序发送或合并", onBatch)
                }
            }
        } else {
            if (current != null) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlayIcon(playback.playing) { playback.toggle(current) }
                    Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                        Text(current.name, maxLines = 1, fontSize = 13.sp, overflow = TextOverflow.Ellipsis)
                        if (state.showWave) VoiceClipWaveform(current, playback.progress,
                            Modifier.fillMaxWidth().height(24.dp), playback::seek)
                    }
                    PanelAction("裁剪") { onTrim(current) }
                    if (!choosingTrim) {
                        if (tab == 0) VoiceIcon(NavIcons.Delete, "从最近使用移除") { onRemove(current) }
                        if (tab != 1) VoiceIcon(NavIcons.Add, "存入语音包") { onSave(current) }
                        else VoiceIcon(NavIcons.Edit, "编辑语音") { onManage(pack?.id, current.id) }
                        VoiceIcon(NavIcons.Send, "发送语音") { onSend(current) }
                    }
                    VoiceIcon(NavIcons.Close, "关闭试听", onClick = playback::stop)
                }
            } else if (!choosingTrim && !draft.isNullOrBlank() && VoiceTool.TTS in state.tools) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(colors.primary.copy(alpha = 0.08f)).clickable { onTool(VoiceTool.TTS) }
                    .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(draft, Modifier.weight(1f).padding(end = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = colors.onSurface, fontSize = 13.sp)
                    Text("草稿转语音", color = colors.primary, fontSize = 13.sp)
                }
            }
            if (choosingTrim) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("点选要裁剪的语音", Modifier.weight(1f), fontSize = 14.sp)
                    if (tab != 3) PanelAction("本地文件") { onTool(VoiceTool.IMPORT) }
                    PanelAction("取消") { state.choosingTrim = false }
                }
            } else VoiceToolbar(state, onTool)
        }
    }
}

@Composable
private fun VoicePackChip(pack: VoicePack, selected: Boolean, enabled: Boolean, onClick: () -> Unit, onEdit: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Row(Modifier.clip(RoundedCornerShape(16.dp))
        .background(if (selected) colors.primary.copy(alpha = 0.12f) else colors.onSurface.copy(alpha = 0.05f))
        .combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onEdit)
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        pack.cover?.let { VoicePackCover(it) }
        Text(pack.name, fontSize = 14.sp, color = if (selected) colors.primary else colors.onSurface)
    }
}

@Composable
private fun VoiceToolbar(state: VoiceBrowserState, onTool: (VoiceTool) -> Unit) {
    if (state.tools.isEmpty()) return
    val colors = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = 5.dp).clip(RoundedCornerShape(18.dp))
        .background(colors.onSurface.copy(alpha = 0.055f))) {
        state.tools.forEach { tool ->
            val (icon, label) = when (tool) {
                VoiceTool.RECORD -> MiuixIcons.Recording to "录音"
                VoiceTool.TTS -> MiuixIcons.VolumeUp to "合成"
                VoiceTool.IMPORT -> MiuixIcons.Import to "导入"
                VoiceTool.TRIM -> MiuixIcons.Cut to "裁剪"
            }
            Column(Modifier.weight(1f).clickable { onTool(tool) }.padding(vertical = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Image(icon, tool.title, Modifier.size(22.dp), colorFilter = ColorFilter.tint(colors.onSurface))
                if (!state.iconsOnly) Text(label, fontSize = 12.sp, color = colors.onSurface)
            }
        }
    }
}

@Composable
private fun VoiceCell(
    clip: VoiceClip,
    state: VoiceBrowserState,
    playback: VoicePlayback,
    modifier: Modifier,
    grid: Boolean,
    compact: Boolean,
    onAction: () -> Unit,
    onLongClick: () -> Unit
) {
    val active = playback.active?.id == clip.id
    val colors = MiuixTheme.colorScheme
    val selecting = state.selecting
    val choosingTrim = state.choosingTrim
    val index = if (selecting) state.selected.indexOfFirst { it.id == clip.id } else -1
    val highlight = if (selecting) index >= 0 else active
    val surface = if (highlight) colors.primary.copy(alpha = 0.14f) else colors.onSurface.copy(alpha = 0.045f)
    val shape = RoundedCornerShape(14.dp)
    val tile = modifier.clip(shape).background(surface).combinedClickable(
        onLongClick = if (choosingTrim) null else onLongClick,
        onClick = {
            when {
                selecting -> state.select(clip)
                choosingTrim || state.direct -> onAction()
                else -> playback.toggle(clip)
            }
        })
    val name: @Composable (Modifier) -> Unit = { label ->
        Text(clip.name, label, maxLines = 1, fontSize = if (grid) 13.sp else 15.sp,
            overflow = TextOverflow.Ellipsis, color = colors.onSurface)
    }
    val controls: @Composable () -> Unit = {
        if (selecting) {
            Text(if (index >= 0) (index + 1).toString() else "○", fontSize = 15.sp,
                color = if (index >= 0) colors.primary else colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(10.dp))
        } else PlayIcon(active && playback.playing) { playback.toggle(clip) }
    }
    if (grid) {
        Column(tile.padding(vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                controls()
                if (!selecting) VoiceActionIcon(choosingTrim, clip.name, 34, onAction)
            }
            name(Modifier.padding(horizontal = 6.dp))
            if (state.showTime) Time(clip.durationMs)
        }
    } else {
        Row(tile.padding(horizontal = 4.dp, vertical = if (compact) 0.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            controls()
            Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                name(Modifier)
                if (state.showWave && !compact) {
                    VoiceClipWaveform(clip, if (active) playback.progress else 0f,
                        Modifier.fillMaxWidth().height(21.dp), if (active && !selecting) playback::seek else null)
                }
            }
            if (state.showTime) Time(clip.durationMs)
            if (!selecting) VoiceActionIcon(choosingTrim, clip.name, onClick = onAction)
        }
    }
}

@Composable
private fun VoiceActionIcon(trim: Boolean, name: String, size: Int = 40, onClick: () -> Unit) {
    if (trim) VoiceIcon(MiuixIcons.Cut, "裁剪$name", size, onClick)
    else VoiceIcon(NavIcons.Send, "发送$name", size, onClick)
}

@Composable
private fun Time(millis: Long) {
    Text(formatAudioTransformTime(millis), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
}

@Composable
private fun PlayIcon(playing: Boolean, onClick: () -> Unit) {
    VoiceIcon(if (playing) NavIcons.Pause else NavIcons.Play, if (playing) "暂停" else "试听", onClick = onClick)
}

@Composable
internal fun VoiceIcon(icon: ImageVector, label: String, size: Int = 40, onClick: () -> Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Image(icon, label, Modifier.size(20.dp), colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.primary))
    }
}

@Composable
internal fun PanelAction(label: String, action: () -> Unit) {
    Text(label, color = MiuixTheme.colorScheme.primary, fontSize = 14.sp,
        modifier = Modifier.clickable(onClick = action).padding(horizontal = 10.dp, vertical = 12.dp))
}

@Composable
private fun Hint(label: String) {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        Text(label, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
    }
}

@Composable
private fun FavoriteVoices(
    state: VoiceBrowserState,
    playback: VoicePlayback,
    modifier: Modifier,
    onUse: (WeChatFavoriteItem, FavoriteVoiceAction) -> Unit
) {
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf(0) }
    LaunchedEffect(request) {
        if (request == 0 && state.favoritesLoaded) return@LaunchedEffect
        loading = true
        failure = false
        try {
            val api = WeChatApis.media()?.favorites() ?: error("收藏未就绪")
            val first = !state.favoritesLoaded
            if (first) state.favorites = withContext(Dispatchers.IO) { api.cachedList().items.filter { it.type == 3 } }
            val (items, more) = withContext(Dispatchers.IO) {
                check(api.canList()) { "收藏列表未就绪" }
                var page = if (first) api.openCachedList() else api.loadNextPage()
                // 原生接口每页包含其它类型，单次浏览只向前多找两页。
                var voices = page.items.filter { it.type == 3 }
                var remaining = 2
                while (voices.size <= state.favorites.size && page.hasMore && remaining-- > 0) {
                    val previous = page.items.size
                    page = api.loadNextPage()
                    if (page.items.size <= previous) break
                    voices = page.items.filter { it.type == 3 }
                }
                voices to page.hasMore
            }
            state.favorites = items
            state.moreFavorites = more
            state.favoritesLoaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            HLog.e("[Hchat:VoicePanel] 收藏加载失败", error)
            failure = true
        } finally {
            loading = false
        }
    }
    val choosingTrim = state.choosingTrim
    val action = if (choosingTrim) FavoriteVoiceAction.TRIM else FavoriteVoiceAction.SEND
    val tapAction = if (choosingTrim || state.direct) action else FavoriteVoiceAction.PLAY
    LazyColumn(modifier.fillMaxWidth(), state = state.tabs.listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(state.favorites, key = { it.localId }) { item ->
            val current = playback.active?.takeIf { it.id == item.localId.toString() }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(MiuixTheme.colorScheme.primary.copy(alpha = if (current != null) 0.12f else 0.035f))
                .clickable { onUse(item, tapAction) }.padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                PlayIcon(current != null && playback.playing) {
                    if (current != null) playback.toggle(current) else onUse(item, FavoriteVoiceAction.PLAY)
                }
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(item.displayTitle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(remember(item) { item.displaySummary() }, fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                VoiceActionIcon(choosingTrim, "收藏语音") { onUse(item, action) }
            }
        }
        item {
            when {
                loading -> Hint("正在读取收藏…")
                failure -> PanelAction("读取失败，重试") { request++ }
                state.moreFavorites -> PanelAction(if (state.favorites.isEmpty()) "继续查找语音收藏" else "加载更多") { request++ }
                state.favorites.isEmpty() -> Hint("暂无收藏语音")
            }
        }
    }
}
