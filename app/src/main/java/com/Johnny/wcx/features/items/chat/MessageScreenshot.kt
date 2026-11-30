package com.Johnny.wcx.features.items.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Environment
import android.view.View
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Info
import com.Johnny.wcx.features.api.core.models.MessageInfo
import com.Johnny.wcx.features.api.ui.WeChatMessageContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.utils.ChatInfoIcon
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/**
 * 消息截图：长按任意消息，把这一条渲染成 PNG 保存到本地。
 */
@Feature(
    name = "消息截图",
    categories = ["聊天"],
    description = "长按消息可把这一条截成图片保存"
)
object MessageScreenshot : SwitchFeature(), WeChatMessageContextMenuApi.IMenuItemsProvider {

    private const val TAG = "MessageScreenshot"

    /** 纯手动 / 空名单即不生效的功能，默认开启，避免用户以为没装。 */
    override val defaultEnabled: Boolean = true

    override fun onEnable() {
        WeChatMessageContextMenuApi.addProvider(this)
    }

    override fun onDisable() {
        WeChatMessageContextMenuApi.removeProvider(this)
    }

    override fun getMenuItems(): List<WeChatMessageContextMenuApi.MenuItem> {
        return listOf(
            WeChatMessageContextMenuApi.MenuItem(
                777301, "截图这条",
                ChatInfoIcon, MaterialSymbols.Outlined.Info, { _ -> true },
                multiSelect = WeChatMessageContextMenuApi.MultiSelectSupport.Unsupported
            ) { view, _, msgInfo ->
                capture(view, msgInfo)
            }
        )
    }

    private fun capture(view: View, msgInfo: MessageInfo) {
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0) {
            showToast("消息视图尚未渲染，请稍后再试")
            return
        }
        val bitmap = runCatching {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            bmp
        }.getOrElse {
            WeLogger.e(TAG, "draw failed", it)
            showToast("截图失败：" + it.message)
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "WCX"
                )
                dir.mkdirs()
                val file = File(dir, "wcx_msg_${msgInfo.id}_${System.currentTimeMillis()}.png")
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                bitmap.recycle()
                WeLogger.i(TAG, "saved ${file.absolutePath}")
                withMain { showToast("已保存 → ${file.absolutePath}") }
            } catch (e: Exception) {
                WeLogger.e(TAG, "save failed", e)
                withMain { showToast("保存失败：" + e.message) }
            }
        }
    }

    private suspend fun withMain(block: () -> Unit) {
        kotlinx.coroutines.withContext(Dispatchers.Main) { block() }
    }
}
