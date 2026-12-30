package h.Hchat.hooks.items.voicepanel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.media.AudioTransformBridge
import h.Hchat.preferences.HchatStorage
import h.Hchat.utils.HLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal data class VoiceClip(
    val id: String,
    val name: String,
    val file: File,
    val durationMs: Long,
    val pinned: Boolean = false,
    val recentAtMillis: Long = 0L
)

internal data class VoicePack(
    val id: String,
    val name: String,
    val cover: File? = null,
    val clips: List<VoiceClip> = emptyList()
)

internal data class VoiceLibrarySnapshot(
    val packs: List<VoicePack>,
    val recent: List<VoiceClip>
)

private const val MB = 1024L * 1024
private const val MAX_AUDIO = 32 * MB
private val audio = AudioTransformBridge()

private fun copyLimited(input: InputStream, output: OutputStream, limit: Long, checkActive: () -> Unit) {
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        require(total <= limit) { "单个文件不能超过 ${limit / MB} MB" }
        output.write(buffer, 0, count)
    }
    require(total > 0) { "文件内容为空" }
}

internal fun copyVoiceDocument(
    context: Context,
    uri: Uri,
    targetDir: File,
    displayName: String? = null,
    video: Boolean = false,
    checkActive: () -> Unit = {}
): File {
    check(targetDir.isDirectory || targetDir.mkdirs()) { "无法创建音频缓存目录" }
    val suffix = (displayName ?: uri.lastPathSegment)?.substringAfterLast('.', "")
        ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) } ?: "audio"
    val target = File.createTempFile("local-", ".$suffix", targetDir)
    try {
        val input = context.contentResolver.openInputStream(uri) ?: error("无法读取所选文件")
        val limit = if (video) 256 * MB else MAX_AUDIO
        input.use { source -> target.outputStream().use { copyLimited(source, it, limit, checkActive) } }
        return target
    } catch (error: Throwable) {
        target.delete()
        throw error
    }
}

internal fun voiceFileDurationMs(file: File): Long = audio.getDuration(file.path)

/** 读写均在工作线程执行，面板打开后始终绑定当时的微信账号。 */
internal class VoicePanelLibrary(context: Context, private val account: String) {
    private val app = context.applicationContext ?: context
    private val root by lazy {
        File(HchatStorage.storageDir(app), "voice_panel/${UUID.nameUUIDFromBytes(account.toByteArray())}")
    }
    private val media get() = File(root, "media")
    private val index get() = File(root, "library.json")
    private var cachedState: State? = null
    private var cachedStamp: Pair<Long, Long>? = null
    private var cachedGeneration = -1L
    private var transactionFiles: MutableSet<File>? = null

    private companion object {
        val lock = Any()
        val mediaName = Regex("[a-f0-9-]{1,64}[.](silk|mp3|wav|flac|ogg|m4a|audio|png)")
        const val MAX_PACK = 256 * MB
        const val MAX_CLIPS = 500
        val generations = ConcurrentHashMap<String, AtomicLong>()
    }

    private class State(val packs: MutableList<VoicePack>, val recent: MutableList<VoiceClip>) {
        fun pack(id: String) = packs.find { it.id == id } ?: error("语音包已不存在")

        fun update(pack: VoicePack) {
            val position = packs.indexOfFirst { it.id == pack.id }
            check(position >= 0) { "语音包已不存在" }
            packs[position] = pack
        }

        fun append(pack: VoicePack, clips: List<VoiceClip>) {
            val all = pack.clips + clips
            require(all.size <= MAX_CLIPS) { "每个语音包最多 500 条语音" }
            require(all.sumOf { it.file.length() } <= MAX_PACK) { "每个语音包音频总量不能超过 256 MB" }
            update(pack.copy(clips = all.sortedByDescending { it.pinned }))
        }

        fun files(): Set<File> = buildSet {
            recent.forEach { add(it.file) }
            packs.forEach { pack ->
                pack.cover?.let { add(it) }
                pack.clips.forEach { add(it.file) }
            }
        }
    }

    fun packs(): List<VoicePack> = synchronized(lock) { read().packs }
    fun clips(packId: String): List<VoiceClip> = synchronized(lock) { read().pack(packId).clips }
    fun recent(): List<VoiceClip> = snapshot().recent

    fun snapshot(): VoiceLibrarySnapshot = synchronized(lock) {
        val state = read()
        VoiceLibrarySnapshot(state.packs.toList(), if (recentEnabled()) state.recent.toList() else emptyList())
    }

    fun removeRecent(id: String) = edit {
        recent.removeAll { it.id == id }
    }
    fun clearRecent() = edit { recent.clear() }

    fun recordRecent(file: File, name: String) {
        if (!recentEnabled()) return
        edit {
            val clip = packs.asSequence().flatMap { it.clips.asSequence() }.plus(recent)
                .find { it.file == file }?.copy(name = validName(name.ifBlank { "语音" }), pinned = false)
                ?: file.inputStream().use { copyAudio(it, name) }
            recent.removeAll { it.file == clip.file }
            recent.add(0, clip.copy(recentAtMillis = System.currentTimeMillis()))
            var total = recent.sumOf { it.file.length() }
            while (recent.size > 30 || total > 64 * MB) total -= recent.removeAt(recent.lastIndex).file.length()
        }
    }

    fun createPack(name: String): VoicePack = edit {
        val title = validName(name)
        require(packs.none { it.name == title }) { "语音包名称已存在" }
        VoicePack(newId(), title).also { packs.add(it) }
    }

    fun renamePack(packId: String, name: String) = edit {
        val title = validName(name)
        require(packs.none { it.id != packId && it.name == title }) { "语音包名称已存在" }
        update(pack(packId).copy(name = title))
    }

    fun removePack(packId: String) = edit {
        require(packs.size > 1) { "请至少保留一个语音包" }
        check(packs.remove(pack(packId)))
    }

    fun setCover(packId: String, uri: Uri?) = edit {
        val pack = pack(packId)
        val cover = uri?.let { open(it).use(::copyCover) }
        update(pack.copy(cover = cover))
    }

    fun add(packId: String, file: File, name: String) = edit {
        val pack = pack(packId)
        val clip = file.inputStream().use { copyAudio(it, name) }
        append(pack, listOf(clip))
    }

    fun addDocuments(packId: String, files: List<Pair<Uri, String>>, checkActive: () -> Unit) = edit {
        val pack = pack(packId)
        require(pack.clips.size + files.size <= MAX_CLIPS) { "每个语音包最多 500 条语音" }
        var remaining = MAX_PACK - pack.clips.sumOf { it.file.length() }
        val clips = files.map { (uri, name) ->
            checkActive()
            val clip = open(uri).use { copyAudio(it, name, checkActive) }
            remaining -= clip.file.length()
            require(remaining >= 0) { "每个语音包音频总量不能超过 256 MB" }
            clip
        }
        checkActive()
        append(pack, clips)
    }

    fun updateClip(packId: String, clipId: String, destinationId: String, name: String, pinned: Boolean) = edit {
        val source = pack(packId)
        val old = source.clips.find { it.id == clipId } ?: error("语音已不存在")
        val updated = old.copy(name = validName(name), pinned = pinned)
        if (packId == destinationId) {
            val clips = source.clips.map { if (it.id == clipId) updated else it }
            update(source.copy(clips = clips.sortedByDescending { it.pinned }))
        } else {
            append(pack(destinationId), listOf(updated))
            update(source.copy(clips = source.clips - old))
        }
    }

    fun removeClip(packId: String, clipId: String) = edit {
        val pack = pack(packId)
        update(pack.copy(clips = pack.clips.filterNot { it.id == clipId }))
    }

    fun removeClips(packId: String, clipIds: Set<String>) = edit {
        if (clipIds.isEmpty()) return@edit
        val pack = pack(packId)
        require(pack.clips.count { it.id in clipIds } == clipIds.size) { "选择的语音已变化，请刷新重试" }
        update(pack.copy(clips = pack.clips.filterNot { it.id in clipIds }))
    }

    fun moveClips(packId: String, clipIds: Set<String>, destinationId: String) = edit {
        if (clipIds.isEmpty() || packId == destinationId) return@edit
        val source = pack(packId)
        val destination = pack(destinationId)
        val selected = source.clips.filter { it.id in clipIds }
        require(selected.size == clipIds.size) { "选择的语音已变化，请刷新重试" }
        append(destination, selected)
        update(source.copy(clips = source.clips.filterNot { it.id in clipIds }))
    }

    fun reorder(packId: String?, ids: List<String>) = edit {
        if (packId == null) {
            val byId = packs.associateBy { it.id }
            require(ids.size == byId.size && ids.toSet() == byId.keys) { "语音包列表已变化，请刷新重试" }
            packs.clear()
            packs.addAll(ids.map(byId::getValue))
        } else {
            val pack = pack(packId)
            val byId = pack.clips.associateBy { it.id }
            require(ids.size == byId.size && ids.toSet() == byId.keys) { "语音列表已变化，请刷新重试" }
            update(pack.copy(clips = ids.map(byId::getValue).sortedByDescending { it.pinned }))
        }
    }

    fun exportPack(
        packId: String,
        uri: Uri,
        clipIds: Set<String>? = null,
        checkActive: () -> Unit
    ) = synchronized(lock) {
        val pack = read().pack(packId)
        val clips = if (clipIds == null) {
            pack.clips
        } else {
            require(clipIds.isNotEmpty()) { "请先选择语音" }
            pack.clips.filter { it.id in clipIds }.also {
                require(it.size == clipIds.size) { "选择的语音已变化，请刷新重试" }
            }
        }
        checkActive()
        require(clips.all { it.file.isFile } && pack.cover?.isFile != false) { "语音包文件不完整" }
        val manifest = JSONObject().put("version", 1).put("name", pack.name)
            .put("cover", pack.cover != null).put("clips", JSONArray(clips.map {
                JSONObject().put("name", it.name).put("pinned", it.pinned)
            }))
        val stream = app.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入所选文件")
        ZipOutputStream(stream.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("pack.json"))
            zip.write(manifest.toString().toByteArray())
            pack.cover?.let {
                zip.putNextEntry(ZipEntry("cover.png"))
                it.inputStream().use { input -> copyLimited(input, zip, 16 * MB, checkActive) }
            }
            clips.forEachIndexed { i, clip ->
                checkActive()
                zip.putNextEntry(ZipEntry("audio/$i"))
                clip.file.inputStream().use { copyLimited(it, zip, MAX_AUDIO, checkActive) }
            }
            checkActive()
            checkAccount()
        }
    }

    fun importPack(uri: Uri, checkActive: () -> Unit): VoicePack = edit {
        ZipInputStream(open(uri).buffered()).use { zip ->
            // 只读取归档中的数据，目录、文件名和 ID 均由本地生成。
            require(zip.nextEntry?.name == "pack.json") { "请选择 Hchat 导出的语音包 ZIP" }
            val bytes = ByteArrayOutputStream()
            copyLimited(zip, bytes, MB, checkActive)
            val manifest = JSONObject(bytes.toString("UTF-8"))
            require(manifest.getInt("version") == 1) { "不支持此语音包版本" }
            val items = manifest.getJSONArray("clips")
            require(items.length() <= MAX_CLIPS) { "每个语音包最多 500 条语音" }
            val base = validName(manifest.getString("name"))
            var name = base
            var suffix = 2
            while (packs.any { it.name == name }) name = "${base.take(72)} (${suffix++})"
            val cover = if (manifest.getBoolean("cover")) {
                require(zip.nextEntry?.name == "cover.png") { "缺少语音包封面" }
                copyCover(zip, checkActive)
            } else null
            var total = 0L
            val clips = List(items.length()) { i ->
                checkActive()
                require(zip.nextEntry?.name == "audio/$i") { "语音包文件不完整" }
                val meta = items.getJSONObject(i)
                val clip = copyAudio(zip, meta.getString("name"), checkActive)
                total += clip.file.length()
                require(total <= MAX_PACK) { "语音包超过 256 MB" }
                clip.copy(pinned = meta.getBoolean("pinned"))
            }
            require(zip.nextEntry == null) { "语音包含多余文件" }
            checkActive()
            VoicePack(newId(), name, cover, clips.sortedByDescending { it.pinned }).also { packs.add(it) }
        }
    }

    private fun open(uri: Uri) = app.contentResolver.openInputStream(uri) ?: error("无法读取所选文件")
    private fun newId() = UUID.randomUUID().toString()
    private fun validName(name: String): String = name.trim().take(80).also {
        require(it.isNotBlank()) { "名称不能为空" }
    }

    private fun copyAudio(input: InputStream, name: String, checkActive: () -> Unit = {}): VoiceClip {
        val temp = File(media, "audio.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        temp.outputStream().use { copyLimited(DigestInputStream(input, digest), it, MAX_AUDIO, checkActive) }
        val duration = voiceFileDurationMs(temp)
        require(duration > 0) { "无法读取音频：$name" }
        val extension = when (audio.getFileType(temp.path)) {
            1 -> "silk"
            2 -> "mp3"
            3 -> "wav"
            4 -> "flac"
            5 -> "ogg"
            7, 8 -> "m4a"
            else -> "audio"
        }
        val file = File(media, "${BigInteger(1, digest.digest()).toString(16)}.$extension")
        if (file.isFile) temp.delete() else {
            check(temp.renameTo(file)) { "保存语音失败" }
            transactionFiles?.add(file)
        }
        return VoiceClip(newId(), validName(name.ifBlank { "语音" }), file, duration)
    }

    private fun copyCover(input: InputStream, checkActive: () -> Unit = {}): File {
        val temp = File(media, "cover.tmp")
        temp.outputStream().use { copyLimited(input, it, 16 * MB, checkActive) }
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
        }
        BitmapFactory.decodeFile(temp.path, options)
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 192) {
            options.inSampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeFile(temp.path, options) ?: error("无法读取封面图片")
        val file = File(media, "${newId()}.png")
        transactionFiles?.add(file)
        try {
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "保存封面失败" } }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun checkAccount() {
        check(account.isNotBlank() && account == WeChatApis.account()?.selfWxId()?.trim()) { "微信账号已变化，请重新打开面板" }
    }

    private fun read(): State {
        val loaded = load()
        val cutoff = recentCutoff()
        if (loaded.recent.none { it.recentAtMillis in 1L until cutoff }) return loaded
        // 到期清理也通过索引事务提交，避免修改已经发布的缓存或删除仍被语音包引用的文件。
        return edit { this }
    }

    private fun load(): State {
        checkAccount()
        val stamp = indexStamp()
        val generation = generation()
        if (cachedState != null && cachedStamp == stamp && cachedGeneration == generation) return cachedState!!
        if (!index.exists()) {
            return State(mutableListOf(VoicePack("default", "常用")), mutableListOf()).also {
                cachedState = it
                cachedStamp = stamp
                cachedGeneration = generation
            }
        }
        val json = JSONObject(index.readText())
        fun file(name: String): File {
            require(mediaName.matches(name)) { "语音文件名无效" }
            return File(media, name)
        }
        // 旧版本可能已把异常时长写进索引。同一文件在语音包和最近记录中只重新检测一次。
        val measured = mutableMapOf<File, Long>()
        fun clips(array: JSONArray, recent: Boolean = false) = MutableList(array.length()) { i ->
            val item = array.getJSONObject(i)
            val recentAt = item.optLong("recentAt", if (recent) stamp.first else 0L)
            val audioFile = file(item.getString("file"))
            val duration = item.optLong("duration", 0L).takeIf { it in 1L..Int.MAX_VALUE.toLong() }
                ?: measured.getOrPut(audioFile) {
                    if (audioFile.isFile) voiceFileDurationMs(audioFile) else 0L
                }
            VoiceClip(item.getString("id"), item.getString("name"), audioFile,
                duration, item.getBoolean("pinned"), recentAt)
        }
        val packs = json.getJSONArray("packs")
        val state = State(MutableList(packs.length()) { i ->
            val pack = packs.getJSONObject(i)
            VoicePack(pack.getString("id"), pack.getString("name"),
                pack.optString("cover").takeIf { it.isNotEmpty() }?.let(::file), clips(pack.getJSONArray("clips")))
        }, clips(json.getJSONArray("recent"), recent = true))
        if (measured.values.any { it > 0L }) {
            try {
                write(state)
                return state
            } catch (error: Exception) {
                checkAccount()
                HLog.e("[Hchat:VoicePanel] 保存修正后的语音时长失败", error)
            }
        }
        cachedState = state
        cachedStamp = stamp
        cachedGeneration = generation
        return state
    }

    private fun write(state: State) {
        fun clips(list: List<VoiceClip>) = JSONArray(list.map {
            JSONObject().put("id", it.id).put("name", it.name).put("file", it.file.name)
                .put("duration", it.durationMs).put("pinned", it.pinned)
                .put("recentAt", it.recentAtMillis)
        })
        val json = JSONObject().put("recent", clips(state.recent)).put("packs", JSONArray(state.packs.map {
            JSONObject().put("id", it.id).put("name", it.name).put("cover", it.cover?.name.orEmpty())
                .put("clips", clips(it.clips))
        }))
        val temp = File(root, "library.tmp")
        temp.outputStream().use {
            it.write(json.toString().toByteArray())
            it.fd.sync()
        }
        checkAccount()
        check(temp.renameTo(index)) { "保存语音包失败" }
        cachedState = state
        cachedStamp = indexStamp()
        generations.computeIfAbsent(index.absolutePath) { AtomicLong() }.incrementAndGet()
        cachedGeneration = generation()
    }

    // 音频可被多个语音包和最近记录共用。写入成功后按新索引清理，失败时只回收新增文件。
    private fun <T> edit(update: State.() -> T): T = synchronized(lock) {
        val loaded = load()
        val oldFiles = loaded.files()
        val state = State(loaded.packs.toMutableList(), loaded.recent.toMutableList())
        check(media.isDirectory || media.mkdirs()) { "无法创建语音包目录" }
        var keep = oldFiles
        val created = linkedSetOf<File>()
        transactionFiles = created
        try {
            val result = state.update()
            val cutoff = recentCutoff()
            state.recent.removeAll { it.recentAtMillis in 1L until cutoff }
            val next = state.files()
            write(state)
            keep = next
            result
        } finally {
            transactionFiles = null
            runCatching {
                (oldFiles - keep).forEach { it.delete() }
                (created - keep).forEach { it.delete() }
                File(media, "audio.tmp").delete()
                File(media, "cover.tmp").delete()
                File(root, "library.tmp").delete()
            }.onFailure { HLog.e("[Hchat:VoicePanel] 清理语音包文件失败", it) }
        }
    }

    private fun recentCutoff(): Long {
        if (!recentEnabled()) return 0L
        val days = VoicePanelSettings.preferences(app).getInt(VoicePanelSettings.RECENT_DAYS, 0)
        return if (days <= 0) 0L else System.currentTimeMillis() - days * 86_400_000L
    }

    private fun indexStamp(): Pair<Long, Long> = index.lastModified() to index.length()

    private fun generation(): Long = generations.computeIfAbsent(index.absolutePath) { AtomicLong() }.get()

    private fun recentEnabled(): Boolean = VoicePanelSettings.preferences(app)
        .getBoolean(VoicePanelSettings.RECENT_ENABLED, true)
}
