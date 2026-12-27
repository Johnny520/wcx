package com.Johnny.wcx.features.items.chat

import android.view.ViewGroup
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import com.Johnny.wcx.features.api.core.WeMessageApi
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
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.items.linkparse.LinkParseFeature
import h.Hchat.hooks.items.linkparse.LinkParseResolver
import h.Hchat.hooks.api.core.WeChatApis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 聊天消息长按「解析」：私聊、群聊都可用。
 *
 * 长按含抖音/小红书公开作品链接的消息（自己发的或别人发的都可以）→ 弹出解析预览，
 * 可播放视频 / 查看动图原图（GIF、PNG），觉得合适再点「发送」发到当前会话；
 * 不点发送就什么都不会发出去，也不依赖自动监听开关。
 */
@Feature(
    name = "链接解析预览",
    categories = ["聊天"],
    description = "长按含抖音/小红书链接的消息，解析预览媒体（含动图与视频），确认后再发送到当前聊天",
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
            isSupported = { message ->
                LinkParseResolver.isEnabled(HostInfo.application) && extractMatch(message) != null
            },
            multiSelect = WeChatMessageContextMenuApi.MultiSelectSupport.Unsupported,
        ) { view, _, message ->
            val match = extractMatch(message) ?: return@MenuItem
            val talker = message.talker
            showComposeDialog(view.context) {
                RequestFullScreenDialog()
                var loading by remember { mutableStateOf(true) }
                var error by remember { mutableStateOf<String?>(null) }
                var media by remember { mutableStateOf<LinkParseResolver.ParsedMedia?>(null) }
                var imageIndex by remember { mutableIntStateOf(0) }
                var sending by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()

                LaunchedEffect(match.url) {
                    withContext(Dispatchers.IO) {
                        val result = runCatching {
                            LinkParseResolver.resolve(match, HostInfo.application.cacheDir)
                        }
                        withContext(Dispatchers.Main) {
                            result.onSuccess { parsed ->
                                media = parsed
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
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            when {
                                loading -> CircularProgressIndicator()
                                error != null -> Text(error.orEmpty())
                                else -> when (val parsed = media) {
                                    is LinkParseResolver.ParsedMedia.Video -> VideoPreview(parsed.file.absolutePath)
                                    is LinkParseResolver.ParsedMedia.Images -> {
                                        val files = parsed.files
                                        val index = imageIndex.coerceIn(0, files.lastIndex)
                                        ImagePreview(files[index].absolutePath)
                                        if (files.size > 1) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                TextButton(onClick = { imageIndex = (index - 1 + files.size) % files.size }) {
                                                    Text("上一张")
                                                }
                                                Text("${index + 1} / ${files.size}")
                                                TextButton(onClick = { imageIndex = (index + 1) % files.size }) {
                                                    Text("下一张")
                                                }
                                            }
                                        }
                                    }
                                    null -> Unit
                                }
                            }
                        }
                    },
                    confirmButton = {
                        val parsed = media
                        if (parsed != null && !sending) {
                            Button(onClick = {
                                sending = true
                                val context = view.context
                                scope.launch(Dispatchers.IO) {
                                    val ok = runCatching { send(talker, parsed) }
                                        .onFailure { WeLogger.e(TAG, "发送解析媒体失败", it) }
                                        .getOrDefault(false)
                                    showToastSuspend(context, if (ok) "已发送到当前聊天" else "发送失败，请稍后重试")
                                    if (ok) onDismiss() else withContext(Dispatchers.Main) { sending = false }
                                }
                            }) { Text("发送") }
                        } else if (sending) {
                            Text("发送中…", modifier = Modifier.padding(horizontal = 8.dp))
                        }
                    },
                    dismissButton = { TextButton(onDismiss) { Text("取消") } },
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

    /** 仅用户点「发送」时调用；图片优先走原字节发送，保住 GIF/PNG 动图。 */
    private suspend fun send(talker: String, media: LinkParseResolver.ParsedMedia): Boolean {
        val ready = WeMessageApi.awaitSendReady()
        if (!ready) WeLogger.w(TAG, "awaitSendReady 未就绪，直接尝试发送链路")
        return when (media) {
            is LinkParseResolver.ParsedMedia.Video -> {
                val viaLinkParse = runCatching {
                    LinkParseFeature.sendVideo(talker, media.file.absolutePath)
                }.onFailure { WeLogger.w(TAG, "LinkParseFeature.sendVideo 失败", it) }.getOrDefault(false)
                val viaHchat = viaLinkParse || runCatching {
                    WeChatApis.media()?.videos()?.send(talker, media.file.absolutePath) ?: false
                }.onFailure { WeLogger.w(TAG, "WeChatVideoApi.send 失败", it) }.getOrDefault(false)
                val ok = viaHchat || WeMessageApi.sendVideo(talker, media.file.absolutePath)
                WeLogger.i(TAG, "发送解析视频 result=$ok ready=$ready linkParse=$viaLinkParse hchat=$viaHchat")
                ok
            }
            is LinkParseResolver.ParsedMedia.Images -> {
                media.files.all { file ->
                    val viaHchat = runCatching {
                        WeChatApis.media()?.images()?.sendOriginal(talker, file.absolutePath) ?: false
                    }.getOrDefault(false)
                    val ok = viaHchat || WeMessageApi.sendImage(talker, file.absolutePath)
                    if (media.files.size > 1) delay(300L)
                    ok
                }
            }
        }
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
                .heightIn(max = 460.dp),
        )
    }

    @Composable
    private fun VideoPreview(path: String) {
        val context = LocalContext.current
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
                    setOnPreparedListener { it.start() }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp),
            onRelease = { it.stopPlayback() },
        )
    }
}
