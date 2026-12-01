package com.Johnny.wcx.activity

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.Keep
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import com.Johnny.wcx.activity.settings.MiuixListScaffold
import com.Johnny.wcx.features.items.payment.AutoOpenRedPackets
import com.Johnny.wcx.ui.utils.theme.ModuleTheme
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Arrow_back
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 自动抢红包设置页（全屏独立页面）。
 *
 * 配置项与原来的设置弹窗完全一致（黑/白名单、手动名单、关键词过滤、群成员过滤、
 * 通知、抢自己的、延迟、极速模式、自动回复），只是改为独立页面形态：
 * 顶部标题 + 返回按钮，两张卡片分组，底部保存按钮。
 *
 * 页面内容由 [AutoOpenRedPackets.SettingsPageContent] 提供，读写的是同一套配置，
 * 和业务逻辑天然一致。
 */
@Keep
class RedPacketSettingsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ModuleTheme {
                RedPacketSettingsPage(onClose = { finish() })
            }
        }
    }

    companion object {
        fun start(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(context, RedPacketSettingsActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}

@Composable
private fun RedPacketSettingsPage(onClose: () -> Unit) {
    MiuixListScaffold(
        title = "自动抢红包",
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = MaterialSymbols.Outlined.Arrow_back,
                    contentDescription = "返回",
                    tint = MiuixTheme.colorScheme.onSurface,
                )
            }
        },
    ) {
        item {
            AutoOpenRedPackets.SettingsPageContent(onBack = onClose, onSaved = onClose)
        }
    }
}
