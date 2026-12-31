package h.Hchat.ui.miuix

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.Johnny.wcx.features.api.core.WeMessageApi
import com.Johnny.wcx.features.api.ui.WeCurrentConversationApi
import com.Johnny.wcx.features.items.chat.panel.voice.VoicePanelRepository
import com.Johnny.wcx.ui.panel.showPanelDialog
import com.Johnny.wcx.utils.AudioUtils
import com.Johnny.wcx.utils.coerceToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * 把上游语音工作台接入 WCX 自有语音面板：复用 WCX 的 PanelDialog 容器、
 * 发送链路（WeMessageApi.sendVoice）与本地语音包存储，不新增独立 Feature 入口。
 */
fun showVoiceStudio(context: Context) {
    val activity = findStudioActivity(context)
    if (activity == null) {
        Toast.makeText(context, "无法打开语音工作台", Toast.LENGTH_SHORT).show()
        return
    }
    showPanelDialog(context) {
        VoiceStudioBody(activity = activity, initialMode = VoiceStudioMode.TTS, onBack = { dismiss() })
    }
}

private fun findStudioActivity(context: Context): Activity? =
    generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>()
        .firstOrNull()

/** 作为「文字转语音」页的第四个引擎内嵌展示，避免叠加第二个弹窗导致透明错位。 */
@Composable
internal fun VoiceStudioEmbedded(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = findStudioActivity(context)
    if (activity == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("无法打开语音工作台")
        }
        return
    }
    VoiceStudioBody(activity = activity, initialMode = VoiceStudioMode.ONLINE_TTS, onBack = onBack)
}

@Composable
private fun VoiceStudioBody(
    activity: Activity,
    initialMode: VoiceStudioMode,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
        var mode by remember { mutableStateOf(initialMode) }
        var input by remember { mutableStateOf<File?>(null) }
        var initialText by remember { mutableStateOf("") }

        VoiceStudioPage(
            activity = activity,
            mode = mode,
            input = input,
            busy = false,
            initialText = initialText,
            inputName = input?.name.orEmpty(),
            onSend = { result ->
                CoroutineScope(Dispatchers.IO).launch {
                    val talker = WeCurrentConversationApi.value
                    if (talker.isBlank()) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "请先进入聊天会话", Toast.LENGTH_SHORT).show()
                        }
                        return@launch
                    }
                    val silk = File(activity.cacheDir, "studio_send_${System.currentTimeMillis()}.silk")
                    val ok = runCatching {
                        AudioUtils.anyToSilk(result.file.absolutePath, silk.absolutePath) &&
                            WeMessageApi.sendVoice(
                                talker,
                                silk.absolutePath,
                                AudioUtils.getDurationMs(result.file.absolutePath).coerceToInt(),
                            )
                    }.getOrDefault(false)
                    runCatching { silk.delete() }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (ok) "已发送语音" else "语音发送失败",
                            Toast.LENGTH_SHORT,
                        ).show()
                        if (ok) dialogScope.dismiss()
                    }
                }
            },
            onSave = { file, name ->
                CoroutineScope(Dispatchers.IO).launch {
                    val packId = VoicePanelRepository.loadPacks().firstOrNull()?.id
                    val res = if (packId == null) {
                        Result.failure(IllegalStateException("没有可用的本地语音包"))
                    } else {
                        runCatching { FileInputStream(file).use { VoicePanelRepository.importVoice(packId, name, it) } }
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (res.isSuccess) "已保存到本地语音包" else "保存失败：${res.exceptionOrNull()?.message}",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            },
            onExport = { file, name ->
                CoroutineScope(Dispatchers.IO).launch {
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                    val safeName = name.filter { it != '/' && it != '\\' }.ifBlank { "voice_studio.m4a" }
                    val res = runCatching {
                        if (!dir.exists()) dir.mkdirs()
                        val out = File(dir, safeName)
                        file.copyTo(out, overwrite = true)
                        out.absolutePath
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            res.fold({ "已导出：$it" }, { "导出失败：${it.message}" }),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            },
            onTrim = {
                mode = VoiceStudioMode.TRIM
            },
            onBack = onBack,
        )
}
