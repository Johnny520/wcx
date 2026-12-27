package h.Hchat.ui.miuix

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import h.Hchat.hooks.items.linkparse.LinkParseSettings
import h.Hchat.preferences.HchatStorage
import h.Hchat.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun LinkParseMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val prefs = remember { HchatStorage.preferences(context, LinkParseSettings.PREFS_NAME) }
    val scroll = MiuixScrollBehavior()
    var showHelp by remember { mutableStateOf(false) }

    WindowDialog(
        show = showHelp,
        title = "链接解析说明",
        onDismissRequest = { showHelp = false },
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            Text("手动解析（推荐，无需打开任何开关）：在任意私聊或群聊长按含抖音 / 小红书链接的消息，点「解析」，可以预览播放、保存视频或音频，觉得合适再点发送。")
            Text("自动解析（可选）：打开下面的开关后，你自己发出的公开作品链接会自动解析并发送图片或视频；别人发的消息不会自动处理，仍可长按手动解析。")
        }
    }

    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scroll,
        topBarActions = {
            Text(
                text = "说明",
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .responsiveTap(onClick = { showHelp = true }),
            )
        },
        bottomBar = { BottomActionBar("返回", onBack) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
            state = rememberLazyListState(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 84.dp
            )
        ) {
            item { SmallTitle(text = "自动解析自己发送的链接") }
            item {
                SettingsCard {
                    SwitchRow(
                        prefs,
                        LinkParseSettings.KEY_ENABLE,
                        "启用链接解析（解析发送的公开作品链接）",
                        "仅自动解析你自己发出的链接；手动长按「解析」不受此开关影响",
                        false
                    )
                    InsetDivider()
                    SwitchRow(prefs, LinkParseSettings.KEY_DOUYIN, "抖音", "开启后识别抖音公开作品链接", false)
                    InsetDivider()
                    SwitchRow(prefs, LinkParseSettings.KEY_XHS, "小红书", "开启后识别小红书公开作品链接", false)
                }
            }
        }
    }
}
