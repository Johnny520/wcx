package com.Johnny.wcx.features.items.chat

import android.view.ViewGroup
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil3.compose.AsyncImage
import com.Johnny.wcx.features.api.core.models.MessageInfo
import com.Johnny.wcx.features.api.core.models.MessageType
import com.Johnny.wcx.features.api.ui.WeChatMessageContextMenuApi
import com.Johnny.wcx.features.core.ApiFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.GlobalImageLoader
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.ChatInfoIcon
import com.Johnny.wcx.ui.utils.RequestFullScreenDialog
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.HostInfo
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToastSuspend
import com.Johnny.wcx.utils.serialization.XmlUtils
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Download
import h.Hchat.hooks.items.linkparse.LinkParseResolver
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 聊天消息长按「解析」：私聊、群聊都可用。
 *
 * 长按含抖音/小红书公开作品链接的消息（自己发的或别人发的都可以）→ 弹出解析预览，
 * 可播放视频 / 查看动图原图（GIF、PNG）、静音、保存视频或音频，
 * 觉得合适再点「发送视频 / 发送音频 / 发送图片」发到当前会话；取消就什么都不会发出去。
 */
@Feature(
    name = "链接解析预览",
    categories = ["聊天"],
    description = "长按含抖音/小红书链接的消息，预览播放、保存视频或音频，确认后再发送到当前聊天",
)
object LinkPreviewMenu : ApiFeature(), WeChatMessageContextMenuApi.IMenuItemsProvider {

    private const val TAG = "LinkPreviewMenu"
    private const val MENU_ID = 777999

    override fun onEnable() {
        runCatching { WeChatMessageContextMenuApi.addProvider(this) }
            .onFailure { WeLogger.e(TAG, "注册消息菜单项失败", it) }
    }

    override fun onDisable() {
        runCatching { WeChatMessageContextMenuApi.removeProvider(this) }
            .onFailure { WeLogger.e(TAG, "注销消息菜单项失败", it) }
    }

    override fun getMenuItems(): List<WeChatMessageContextMenuApi.MenuItem> = listOf(
        WeChatMessageContextMenuApi.MenuItem(
            id = MENU_ID,
            text = "解析",
            drawable = ChatInfoIcon,
            imageVector = MaterialSymbols.Outlined.Download,
            isSupported = { message -> extractMatch(message) != null },
            multiSelect = WeChatMessageContextMenuApi.MultiSelectSupport.Unsupported,
        ) { view, _, message ->
            val match = extractMatch(message) ?: return@MenuItem
            val talker = message.talker
            showComposeDialog(view.context) {
                RequestFullScreenDialog()
                var loading by remember { mutableStateOf(true) }
                var error by remember { mutableStateOf<String?>(null) }
                var media by remember { mutableStateOf<LinkParseResolver.ParsedMedia?>(null) }
                var audio by remember { mutableStateOf<File?>(null) }
                var imageIndex by remember { mutableIntStateOf(0) }
                var muted by remember { mutableStateOf(false) }
                var busy by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()

                LaunchedEffect(match.url) {
                    withContext(Dispatchers.IO) {
                        val result = runCatching {
                            val parsed = LinkParseResolver.resolve(match, HostInfo.application.cacheDir)
                            val audioFile = (parsed as? LinkParseResolver.ParsedMedia.Video)
                                ?.let { LinkMediaActions.extractAudio(it.file) }
                            parsed to audioFile
                        }
                        withContext(Dispatchers.Main) {
                            result.onSuccess { (parsed, audioFile) ->
                                media = parsed
                                audio = audioFile
                                if (parsed == null) error = "没有解析出可播放的内容，链接可能已失效或需要登录"
                            }.onFailure { t ->
                                WeLogger.w(TAG, "链接解析预览失败", t)
                                error = "解析失败：${t.message ?: "未知错误"}"
                            }
                            loading = false
                        }
                    }
                }

                AlertDialogContent(
                    title = { Text("链接解析预览") },
                    text = {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            when {
                                loading -> CircularProgressIndicator()
                                error != null -> Text(error.orEmpty())
                                else -> when (val parsed = media) {
                                    is LinkParseResolver.ParsedMedia.Video -> {
                                        VideoPreview(parsed.file.absolutePath, muted) { muted = it }
                                        ActionRow(enabled = !busy) {
                                            TextButton(onClick = {
                                                busy = true
                                                scope.launch(Dispatchers.IO) {
                                                    val ok = runCatching {
                                                        LinkMediaActions.saveVideo(view.context, parsed.file)
                                                    }.getOrDefault(false)
                                                    showToastSuspend(view.context, if (ok) "视频已保存" else "保存失败")
                                                    withContext(Dispatchers.Main) { busy = false }
                                                }
                                            }) { Text("保存视频") }
                                            val audioFile = audio
                                            if (audioFile != null) {
                                                TextButton(onClick = {
                                                    busy = true
                                                    scope.launch(Dispatchers.IO) {
                                                        val ok = runCatching {
                                                            LinkMediaActions.saveAudio(view.context, audioFile)
                                                        }.getOrDefault(false)
                                                        showToastSuspend(view.context, if (ok) "音频已保存" else "保存失败")
                                                        withContext(Dispatchers.Main) { busy = false }
                                                    }
                                                }) { Text("保存音频") }
                                            }
                                        }
                                        ActionRow(enabled = !busy) {
                                            Button(onClick = {
                                                busy = true
                                                scope.launch(Dispatchers.IO) {
                                                    val ok = runCatching {
                                                        LinkMediaActions.sendVideo(talker, parsed.file)
                                                    }.getOrDefault(false)
                                                    showToastSuspend(view.context, if (ok) "视频已发送" else "发送失败")
                                                    if (ok) onDismiss() else withContext(Dispatchers.Main) { busy = false }
                                                }
                                            }) { Text("发送视频") }
                                            val audioFile = audio
                                            if (audioFile != null) {
                                                Button(onClick = {
                                                    busy = true
                                                    scope.launch(Dispatchers.IO) {
                                                        val ok = runCatching {
                                                            LinkMediaActions.sendAudio(talker, audioFile)
                                                        }.getOrDefault(false)
                                                        showToastSuspend(view.context, if (ok) "音频已发送" else "发送失败")
                                                        if (ok) onDismiss() else withContext(Dispatchers.Main) { busy = false }
                                                    }
                                                }) { Text("发送音频") }
                                            }
                                        }
                                    }
                                    is LinkParseResolver.ParsedMedia.Images -> {
                                        val files = parsed.files
                                        val index = imageIndex.coerceIn(0, files.lastIndex)
                                        ImagePreview(files[index].absolutePath)
                                        if (files.size > 1) {
                                            ActionRow {
                                                TextButton(onClick = { imageIndex = (index - 1 + files.size) % files.size }) {
                                                    Text("上一张")
                                                }
                                                Text("${index + 1} / ${files.size}")
                                                TextButton(onClick = { imageIndex = (index + 1) % files.size }) {
                                                    Text("下一张")
                                                }
                                            }
                                        }
                                        ActionRow(enabled = !busy) {
                                            Button(onClick = {
                                                busy = true
                                                scope.launch(Dispatchers.IO) {
                                                    val ok = files.all { file ->
                                                        runCatching { LinkMediaActions.sendImage(talker, file) }
                                                            .getOrDefault(false)
                                                    }
                                                    showToastSuspend(view.context, if (ok) "图片已发送" else "发送失败")
                                                    if (ok) onDismiss() else withContext(Dispatchers.Main) { busy = false }
                                                }
                                            }) { Text("发送图片") }
                                        }
                                    }
                                    null -> Unit
                                }
                            }
                        }
                    },
                    dismissButton = { TextButton(onDismiss) { Text("关闭") } },
                    fillHeight = true,
                )
            }
        },
    )

    private fun extractMatch(message: MessageInfo) = buildList {
        add(message.actualContent)
        if (message.type?.code == MessageType.APP.code || message.content.contains("<msg")) {
            add(XmlUtils.extractXmlTag(message.content, "url"))
            add(XmlUtils.extractXmlTag(message.content, "title"))
            add(XmlUtils.extractXmlTag(message.content, "des"))
        }
    }.firstNotNullOfOrNull { text ->
        text.takeIf { it.isNotBlank() }?.let { LinkParseResolver.findMatch(it) }
    }

    @Composable
    private fun ActionRow(
        enabled: Boolean = true,
        content: @Composable RowScope.() -> Unit,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }

    @Composable
    private fun ImagePreview(path: String) {
        AsyncImage(
            model = path,
            contentDescription = null,
            imageLoader = GlobalImageLoader,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp),
        )
    }

    @Composable
    private fun VideoPreview(path: String, muted: Boolean, onMuteChange: (Boolean) -> Unit) {
        var mediaPlayer by remember { mutableStateOf<android.media.MediaPlayer?>(null) }
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                        setVideoPath(path)
                        val controller = MediaController(ctx)
                        controller.setAnchorView(this)
                        setMediaController(controller)
                        setOnPreparedListener { mp ->
                            mediaPlayer = mp
                            mp.setVolume(if (muted) 0f else 1f, if (muted) 0f else 1f)
                            mp.start()
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                onRelease = { it.stopPlayback(); mediaPlayer = null },
            )
            TextButton(onClick = {
                val next = !muted
                onMuteChange(next)
                val volume = if (next) 0f else 1f
                mediaPlayer?.setVolume(volume, volume)
            }) { Text(if (muted) "取消静音" else "静音") }
        }
    }
}
