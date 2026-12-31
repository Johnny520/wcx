package h.Hchat.hooks.items.voicepanel

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import h.Hchat.hooks.items.audiotransform.AudioTransformSegmenter
import h.Hchat.hooks.items.textvoice.AndroidTtsFileSynthesizer
import h.Hchat.hooks.items.textvoice.BiliTextVoiceClient
import h.Hchat.hooks.items.textvoice.TextVoiceSettings
import h.Hchat.media.AudioTransformBridge
import h.Hchat.utils.HLog
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

internal class VoiceStudioSession(
    private val context: Context,
    private val scope: CoroutineScope
) {
    data class Result(val file: File, val title: String, val synthesizedText: String? = null)

    var result by mutableStateOf<Result?>(null)
        private set
    // 本页生成的原件归会话所有，重裁时只替换片段。外部传入的音频由面板管理。
    var trimSource by mutableStateOf<Result?>(null)
        private set
    var error by mutableStateOf("")
        private set
    var processing by mutableStateOf("")
        private set
    var recordingSince by mutableStateOf(0L)
        private set

    private var stopSignal: CompletableDeferred<Unit>? = null
    @Volatile private var online: BiliTextVoiceClient? = null
    @Volatile private var onlineSynthesis: OnlineVoiceSynthesisClient? = null
    @Volatile private var tts: AndroidTtsFileSynthesizer? = null
    private var job: Job? = null
    private val closed = AtomicBoolean(false)
    private val trimCancelled = AtomicBoolean(false)

    fun synthesize(text: String, engine: String, voice: String, rate: Float) {
        val useTts = TextVoiceSettings.isTtsEngine(engine)
        produce("正在合成", if (useTts) ".wav" else ".mp3", text.take(24), text) { output ->
            runInterruptible {
                if (useTts) {
                    val synthesizer = AndroidTtsFileSynthesizer(context)
                    tts = synthesizer
                    ensureActive()
                    synthesizer.synthesize(text, TextVoiceSettings.ttsPackage(engine), voice, rate, false, output)
                } else {
                    val client = online ?: BiliTextVoiceClient().also { online = it }
                    ensureActive()
                    client.synthesize(
                        text,
                        TextVoiceSettings.voiceId(voice),
                        TextVoiceSettings.onlineSpeechRate(rate),
                        output
                    )
                }
            }
        }
    }

    fun synthesizeOnline(text: String, voiceId: String, apiKey: String, options: OnlineTtsOptions) {
        produce("正在合成", ".mp3", text.take(24), text) { output ->
            runInterruptible {
                val client = onlineSynthesis ?: OnlineVoiceSynthesisClient().also { onlineSynthesis = it }
                ensureActive()
                client.synthesize(text, voiceId, apiKey, options, output)
            }
        }
    }

    fun editResult() {
        if (trimSource != null || processing.isNotEmpty()) return
        trimSource = result ?: return
        result = null
        error = ""
    }

    fun returnToSource() {
        val source = trimSource ?: return
        trimCancelled.set(true)
        job?.cancel()
        reset()
        result = source
        trimSource = null
    }

    fun trim(source: File, start: Long, end: Long, adjustments: VoiceAdjustments) {
        if (closed.get() || processing.isNotEmpty()) return
        trimCancelled.set(false)
        // 片段不代表完整的合成文字，发送它时应保留聊天草稿。
        produce("正在裁剪", ".silk", "裁剪片段") { output ->
            AudioTransformSegmenter.prepare(
                bridge = AudioTransformBridge(),
                sourcePath = source.absolutePath,
                cacheDir = context.cacheDir,
                // 按采样点向外取整后，恰好整秒的片段也可能多出一个采样点。
                durationSeconds = (end - start) / 1000L + 1L,
                startMillis = start,
                endMillis = end,
                cancelled = trimCancelled,
                editPcm = if (adjustments.enabled) { pcm, rate -> adjustments.apply(pcm, rate, trimCancelled) } else null,
                onProgress = {}
            ).use { batch ->
                val segment = batch.segments.single().file
                if (!segment.renameTo(output)) {
                    segment.copyTo(output, overwrite = true)
                }
            }
        }
    }

    fun startRecording() {
        if (processing.isNotEmpty()) return
        val stop = CompletableDeferred<Unit>()
        stopSignal = stop
        produce("正在准备录音", ".m4a", "录音") { output ->
            @Suppress("DEPRECATION")
            val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            try {
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioChannels(1)
                recorder.setAudioSamplingRate(44100)
                recorder.setAudioEncodingBitRate(96000)
                recorder.setOutputFile(output.absolutePath)
                recorder.setOnErrorListener { _, what, extra ->
                    stop.completeExceptionally(IllegalStateException("录音中断（$what / $extra）"))
                }
                recorder.prepare()
                ensureActive()
                if (stop.isCompleted) throw CancellationException()
                recorder.start()
                withContext(Dispatchers.Main) { recordingSince = SystemClock.elapsedRealtime() }
                stop.await()
                recorder.stop()
            } finally {
                recorder.release()
            }
        }
    }

    fun stopRecording() {
        stopSignal?.complete(Unit)
    }

    private fun produce(
        status: String,
        suffix: String,
        title: String,
        synthesizedText: String? = null,
        block: suspend CoroutineScope.(File) -> Unit
    ) {
        if (closed.get() || processing.isNotEmpty()) return
        error = ""
        processing = status
        // 立即进入 try/finally，避免生成后立刻返回时 processing 一直未复位。
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var temporary: File? = null
            try {
                val output = withContext(Dispatchers.IO) {
                    val target = File.createTempFile("voice_studio_", suffix, context.cacheDir)
                    temporary = target
                    block(target)
                    check(target.length() > 0) { "音频文件为空" }
                    target
                }
                reset()
                result = Result(output, title, synthesizedText)
                temporary = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                ensureActive()
                if (!closed.get()) {
                    HLog.e("[Hchat:VoiceStudio] $status 失败", failure)
                    error = if (stopSignal != null) {
                        "录音失败，请检查麦克风权限或录制更长时间"
                    } else {
                        failure.message ?: "音频生成失败"
                    }
                }
            } finally {
                temporary?.delete()
                stopSignal = null
                recordingSince = 0L
                processing = ""
            }
        }
    }

    fun reset() {
        result?.file?.delete()
        result = null
        error = ""
    }

    fun close() {
        closed.set(true)
        trimCancelled.set(true)
        job?.cancel()
        online?.cancelAll()
        onlineSynthesis?.cancelAll()
        tts?.cancelAll()
        reset()
        trimSource?.file?.delete()
        trimSource = null
    }
}
