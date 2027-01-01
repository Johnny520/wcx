package com.Johnny.wcx.dexkit.cache

import com.Johnny.wcx.constants.Preferences
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.features.core.BaseFeature
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.fs.KnownPaths
import com.Johnny.wcx.utils.fs.createDirsSafe
import com.Johnny.wcx.utils.unreachable
import org.json.JSONObject
import java.nio.file.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Dex 缓存管理器
 * 负责管理 Dex 查找结果的缓存，支持版本控制和增量更新。
 *
 * 缓存的 key → value 由各 [com.Johnny.wcx.dexkit.dsl.BaseDexDelegate] 直接提供
 */
object DexCacheManager {

    private const val TAG = "DexCacheManager"

    private const val CACHE_DIR_NAME = "dex_cache"
    private const val CACHE_FILE_SUFFIX = ".json"
    private const val KEY_HOST_VERSION = "host_version"
    private const val KEY_MIRROR_VERSION = "dex_cache_mirror_version"
    private const val MIRROR_PREFIX = "dex_cache_mirror_"
    private const val KEY_STRICT_HASH = "dex_cache_strict_hash"

    private val cacheDir: Path by lazy {
        (KnownPaths.moduleData / CACHE_DIR_NAME).createDirsSafe()
    }

    fun init(currentVer: String) {
        val cachedVer = WePrefs.getString(KEY_HOST_VERSION)
        if (cachedVer != currentVer) {
            WeLogger.i(TAG, "host version changed: $cachedVer -> $currentVer, resetting all cache")
            clearAllCache()
            Preferences.noDexResolve = false
            WeLogger.i(TAG, "disabling NO_DEX_RESOLVE due to host version change")
        }

        if (WePrefs.getString(KEY_MIRROR_VERSION) != currentVer) {
            clearMirror()
            WePrefs.putString(KEY_MIRROR_VERSION, currentVer)
        }

        WePrefs.putString(KEY_HOST_VERSION, currentVer)
    }

    /**
     * 检查 Feature 的缓存是否完整有效。
     *
     * 默认有效条件：缓存（文件或镜像）存在 + [item] 的每个委托 key 都有非空值。
     * 源码 methodHash 变化不再直接使缓存失效，而是触发后台静默重解析
     * （见 [getHashOutdatedItems]）：旧缓存照常装载，避免改一行 Feature 代码就
     * 整项不装、弹 DexResolver 阻断用户。
     * 打开严格模式（[setStrictHashMode]）可一键回退到旧的 hash 阻断行为。
     */
    fun isItemCacheValid(item: IResolveDex): Boolean {
        if (item !is BaseFeature) unreachable()

        val json = readItemJson(item)
        if (json == null) {
            WeLogger.d(TAG, "cache not found for ${item.name}")
            return false
        }

        return try {
            if (isStrictHashMode()) {
                val currentHash = calculateMethodHash(item)
                if (currentHash != null) {
                    val cachedHash = json.optString("methodHash", "")
                    if (cachedHash != currentHash) {
                        WeLogger.d(
                            TAG,
                            "strict hash mismatch for ${item.displayName}: cached=$cachedHash, current=$currentHash"
                        )
                        return false
                    }
                }
            }

            // 每个委托对应一个 key，全部必须存在且非空
            val missingOrEmpty = item.dexDelegates.filter { delegate ->
                val v = json.optString(delegate.key, "")
                v.isEmpty() || v == "null"
            }

            if (missingOrEmpty.isNotEmpty()) {
                WeLogger.d(TAG, "cache incomplete for ${item.displayName}, missing keys: ${missingOrEmpty.map { it.key }}")
                return false
            }

            true
        } catch (e: Exception) {
            WeLogger.e(TAG, "failed to read cache for: ${item.displayName}", e)
            false
        }
    }

    /**
     * 将 [item] 所有委托的当前描述符持久化到缓存文件。
     * 数据来自 [IResolveDex.collectDescriptors]。
     */
    fun saveItemCache(item: IResolveDex) {
        if (item !is BaseFeature) {
            error("item is not BaseFeature")
        }

        val cacheFile = getCacheFile(item.name)
        try {
            val json = JSONObject()
            // hash 缺失时跳过该字段而不是抛错：委托描述符照常持久化，
            // 下次启动按 key 完整性校验（见 isItemCacheValid），item 可正常启用。
            calculateMethodHash(item)?.let { json.put("methodHash", it) }
            json.put("timestamp", System.currentTimeMillis())

            item.collectDescriptors().forEach { (key, value) ->
                json.put(key, value)
            }

            val text = json.toString(2)
            cacheFile.writeText(text)
            // 双写镜像：缓存目录被清理或不可写时，仍能从 MMKV 恢复适配结果
            runCatching { WePrefs.putString(mirrorKey(item.name), text) }
                .onFailure { WeLogger.w(TAG, "cache mirror save failed for ${item.displayName}", it) }
            WeLogger.d(TAG, "cache saved for: ${item.displayName}")
        } catch (e: Exception) {
            WeLogger.e(TAG, "failed to save cache for: ${item.displayName}", e)
        }
    }

    /**
     * 从缓存文件加载原始 Map（不包含元数据 key）。
     * 由 [IResolveDex.loadFromCache] 消费，后者负责逐委托分发。
     */
    fun loadItemCache(item: IResolveDex): Map<String, Any>? {
        if (item !is BaseFeature) {
            error("item is not BaseFeature")
        }

        val json = readItemJson(item) ?: return null
        return try {
            buildMap {
                for (key in json.keys()) {
                    if (key !in META_KEYS) put(key, json.get(key))
                }
            }
        } catch (e: Exception) {
            WeLogger.e(TAG, "failed to load cache for: ${item.displayName}", e)
            null
        }
    }

    fun deleteCache(path: String) {
        getCacheFile(path).deleteIfExists()
        runCatching { WePrefs.remove(mirrorKey(path)) }
    }

    fun clearAllCache() {
        cacheDir.listDirectoryEntries().forEach { path ->
            path.deleteIfExists()
        }
        clearMirror()
        clearSuppressed()
        WeLogger.i(TAG, "all cache cleared")
    }

    // ── 「已经适配过、但锚点在本微信版本确实不存在」抑制表 ────────────────────
    // resolveInlineDex 是逐委托容错的：某个锚点彻底失效时它不会抛异常，DexResolver
    // 会把这个 item 记成「成功」并写缓存，但缓存里仍然缺这个 key → 下次启动又判
    // outdated → 又弹「DEX 适配」→ 用户点重启 → 又弹，无限循环。
    // 记录「功能名@微信版本」，同版本不再重复弹窗（版本一变 clearAllCache 会清空重试）。
    private const val KEY_SUPPRESSED_ITEMS = "dex_adapt_suppressed_items"
    private const val KEY_SUPPRESSED_VERSION = "dex_adapt_suppressed_version"

    fun suppressItem(item: IResolveDex) {
        if (item !is BaseFeature) return
        val name = item.displayName
        val version = WePrefs.getString(KEY_HOST_VERSION).orEmpty()
        val items = readSuppressed(version)
        if (!items.add(name)) return
        WePrefs.putString(KEY_SUPPRESSED_VERSION, version)
        WePrefs.putString(KEY_SUPPRESSED_ITEMS, items.joinToString("\n"))
        WeLogger.w(
            TAG,
            "adapted but still incomplete: [$name] (host $version) — will not prompt again until host changes",
        )
    }

    fun isSuppressed(item: IResolveDex): Boolean {
        if (item !is BaseFeature) return false
        val version = WePrefs.getString(KEY_HOST_VERSION).orEmpty()
        return item.displayName in readSuppressed(version)
    }

    fun clearSuppressed() {
        runCatching {
            WePrefs.putString(KEY_SUPPRESSED_ITEMS, "")
            WePrefs.putString(KEY_SUPPRESSED_VERSION, "")
        }.onFailure { WeLogger.w(TAG, "clearSuppressed failed", it) }
    }

    private fun readSuppressed(version: String): MutableSet<String> {
        if (version.isBlank()) return mutableSetOf()
        if (WePrefs.getString(KEY_SUPPRESSED_VERSION).orEmpty() != version) return mutableSetOf()
        return WePrefs.getString(KEY_SUPPRESSED_ITEMS).orEmpty()
            .split('\n')
            .filter { it.isNotBlank() }
            .toMutableSet()
    }

    fun getOutdatedItems(items: List<IResolveDex>): List<IResolveDex> =
        items.filter { !isItemCacheValid(it) }

    /**
     * 仅因模块源码变化导致 methodHash 不匹配、但缓存本身仍完整可用的项。
     * 这些项照常从旧缓存装配并启动，同时在后台静默重解析，成功后原子替换缓存。
     */
    fun getHashOutdatedItems(items: List<IResolveDex>): List<IResolveDex> =
        items.filter { item ->
            if (isStrictHashMode()) return@filter false
            val json = readItemJson(item) ?: return@filter false
            val currentHash = calculateMethodHash(item) ?: return@filter false
            json.optString("methodHash", "") != currentHash
        }

    fun isStrictHashMode(): Boolean = WePrefs.getBoolOrFalse(KEY_STRICT_HASH)

    /** 供模块自检页展示的缓存概况。 */
    fun cacheSummary(): String {
        val files = runCatching {
            cacheDir.listDirectoryEntries().count { it.toString().endsWith(CACHE_FILE_SUFFIX) }
        }.getOrDefault(0)
        val mirrors = runCatching {
            WePrefs.default.getAll().keys.count { it.startsWith(MIRROR_PREFIX) }
        }.getOrDefault(0)
        return "缓存 $files 项 / 镜像 $mirrors 项 / " +
            if (isStrictHashMode()) "严格 hash 校验" else "双轨静默适配"
    }

    fun suppressedItemNames(): List<String> {
        val version = WePrefs.getString(KEY_HOST_VERSION).orEmpty()
        return readSuppressed(version).toList()
    }

    fun setStrictHashMode(enabled: Boolean) {
        WePrefs.putBool(KEY_STRICT_HASH, enabled)
    }

    private fun mirrorKey(name: String): String = MIRROR_PREFIX + name.replace("/", "_")

    /** 文件优先，文件缺失或损坏时回落到 MMKV 镜像。 */
    private fun readItemJson(item: IResolveDex): JSONObject? {
        if (item !is BaseFeature) unreachable()
        val cacheFile = getCacheFile(item.name)
        if (cacheFile.exists()) {
            try {
                return JSONObject(cacheFile.readText())
            } catch (e: Exception) {
                WeLogger.w(TAG, "cache file unreadable for ${item.displayName}, trying mirror", e)
            }
        }
        val mirror = WePrefs.getString(mirrorKey(item.name))
        if (mirror.isNullOrBlank()) return null
        return try {
            JSONObject(mirror)
        } catch (e: Exception) {
            WeLogger.w(TAG, "cache mirror unreadable for ${item.displayName}", e)
            null
        }
    }

    private fun clearMirror() {
        runCatching {
            WePrefs.default.getAll().keys.filter { it.startsWith(MIRROR_PREFIX) }.forEach { WePrefs.remove(it) }
        }.onFailure { WeLogger.w(TAG, "clearMirror failed", it) }
    }

    // ---------------------------------------------------------------------------

    private val META_KEYS = setOf("methodHash", "timestamp")

    private fun getCacheFile(path: String): Path =
        cacheDir / (path.replace("/", "_") + CACHE_FILE_SUFFIX)

    /**
     * 获取 resolveDex 方法编译时生成的哈希，用于检测实现变化。
     * 返回 null 表示编译期未注册该 item 的 hash（构建期生成器漏注册）：
     * 调用方必须降级处理（跳过 hash 比对），绝不允许因此抛异常崩微信。
     */
    private fun calculateMethodHash(item: IResolveDex): String? {
        val className = item.javaClass.name
        val hash = GeneratedMethodHashes.HASHES[className]
        if (hash.isNullOrBlank()) {
            WeLogger.e(
                TAG,
                "no method hash registered for item $className; " +
                        "hash-based invalidation disabled for it, falling back to key-completeness check only"
            )
            return null
        }
        return hash
    }
}
