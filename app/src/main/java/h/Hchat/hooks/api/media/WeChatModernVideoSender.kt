package h.Hchat.hooks.api.media

import com.Johnny.wcx.utils.WeLogger
import h.Hchat.dexkit.DexMethodCache
import h.Hchat.hooks.core.DexInstallScheduler
import h.Hchat.hooks.core.FeatureContext
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Newer WeChat video pipeline, covering both the 8.0.80 constructor shape and
 * the 8.0.81 factory shape (owner.ik(params) + owner.nk(task) which launches internally).
 * Discovery is fail-closed and runs through the shared DexKit gate.
 */
internal class WeChatModernVideoSender(
    private val context: FeatureContext,
    private val legacy: WeChatVideoApi
) {
    private val bridge = context.dexBridgeHolder()
    private val methodPrefs = DexMethodCache.prefs(context.hostContext(), CACHE_PREFS)
    private var bindings: Bindings? = null

    @Synchronized
    fun prepare(): Boolean {
        if (bindings != null) return true
        val runtimeKey = DexMethodCache.runtimeKey(context.hostContext(), context.hostClassLoader())
        if (runtimeKey.isBlank()) return false
        loadBindings(runtimeKey)?.let {
            bindings = it
            return true
        }

        clearCache(runtimeKey)
        var discovered: Bindings? = null
        runCatching {
            DexInstallScheduler.runDexKitTask { discovered = discover() }
        }
        val result = discovered ?: return false
        saveCache(runtimeKey, result)
        bindings = result
        return true
    }

    /** True indicates enqueue only, not delivery. Keep the source until the host finishes copying it. */
    fun send(talker: String, path: String): Boolean {
        if (talker.isBlank() || !File(path).isFile) return false
        if (!prepare()) {
            WeLogger.w(TAG, "modern_video_prepare_failed: DexKit 未定位到新版视频发送器")
            return false
        }
        val api = bindings ?: return false
        return runCatching {
            val thumb = legacy.generateThumb(path, File(path).parentFile)
            if (thumb.isNullOrBlank() || !File(thumb).isFile) {
                WeLogger.w(TAG, "modern_video_send_failed: 缩略图生成失败")
                return false
            }
            val filename = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date()) +
                System.currentTimeMillis().toString().takeLast(3) + "@" + talker
            val element = if (api.crossParams != null) {
                val cross = newDefaultInstance(api.crossParams)
                if (cross == null) {
                    WeLogger.w(TAG, "modern_video_send_failed: crossParams 构造失败")
                    return false
                }
                val length = File(path).length().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                api.element.newInstance(filename, path, thumb, false, length, cross, null)
            } else {
                api.element.newInstance(filename, path, thumb, false, 0, null, null, 0x60, null)
            }
            val option = api.option?.newInstance(api.gallery)
            val params = api.params.newInstance(talker, element, false, option)
            val task = api.factory?.invoke(api.owner, params) ?: api.task?.newInstance(params)
            if (task == null) {
                WeLogger.w(TAG, "modern_video_send_failed: 任务构造失败")
                return false
            }
            api.submit.invoke(api.owner, task)
            true
        }.onFailure {
            WeLogger.e(TAG, "modern_video_send_failed", it)
        }.getOrDefault(false)
    }

    private fun loadBindings(runtimeKey: String): Bindings? {
        val loader = context.hostClassLoader()
        val params = DexMethodCache.loadConstructor(methodPrefs, runtimeKey, loader, CACHE_PARAMS) ?: return null
        val element = DexMethodCache.loadConstructor(methodPrefs, runtimeKey, loader, CACHE_ELEMENT) ?: return null
        val submit = DexMethodCache.load(methodPrefs, runtimeKey, loader, CACHE_SUBMIT) ?: return null
        val factory = DexMethodCache.load(methodPrefs, runtimeKey, loader, CACHE_FACTORY)
        val task = DexMethodCache.loadConstructor(methodPrefs, runtimeKey, loader, CACHE_TASK)
        val crossParams = DexMethodCache.loadConstructor(methodPrefs, runtimeKey, loader, CACHE_CROSS_PARAMS)
        val owner = resolveOwner(submit.declaringClass) ?: return null
        return validateBindings(params, params.parameterTypes[1], task, factory, submit, owner, crossParams)
    }

    private fun discover(): Bindings? {
        val loader = context.hostClassLoader()
        fun load(name: String) = runCatching { loader.loadClass(name) }.getOrNull()
        val paramsConstructors = bridge.findClassesByStrings("VideoSendParams(toUser='")
            .mapNotNull(::load).distinct().flatMap { cls ->
                cls.declaredConstructors.filter { constructor ->
                    val p = constructor.parameterTypes
                    p.size == 4 && p[0] == String::class.java && p[2] == Boolean::class.javaPrimitiveType
                }
            }
        if (paramsConstructors.size != 1) return null
        val params = paramsConstructors.single()
        val paramsClass = params.declaringClass

        val submits = bridge.findMethodsByStrings(
            "MicroMsg.video.VideoSendFeatureServicesendAsync only support SendVideoTask Type"
        ).flatMap { info ->
            load(info.className)?.declaredMethods?.filter { method ->
                method.name == info.methodName && method.parameterCount == 1 &&
                    !Modifier.isStatic(method.modifiers)
            }.orEmpty()
        }.distinctBy { it.toGenericString() }
        if (submits.size != 1) return null
        val submit = submits.single()
        val ownerClass = submit.declaringClass

        // 8.0.81: owner.ik(params) returns the task; owner.nk(task) launches the send internally.
        val factory = ownerClass.declaredMethods.singleOrNull { method ->
            method.parameterCount == 1 && method.parameterTypes[0] == paramsClass &&
                method.returnType != Void.TYPE && !Modifier.isStatic(method.modifiers)
        }
        val taskConstructor = if (factory == null) {
            val candidates = bridge.findClassesByStrings(
                "MicroMsg.VideoMsg.SendVideoTask", "copy video file failed.target file path"
            ).mapNotNull(::load).distinct().flatMap { cls ->
                cls.declaredConstructors.filter { it.parameterTypes.contentEquals(arrayOf(paramsClass)) }
            }
            if (candidates.size != 1) return null
            candidates.single()
        } else null
        val taskClass = factory?.returnType ?: taskConstructor?.declaringClass ?: return null
        if (!submit.parameterTypes[0].isAssignableFrom(taskClass)) return null
        val owner = resolveOwner(ownerClass) ?: return null

        return validateBindings(params, params.parameterTypes[1], taskConstructor,
            factory, submit, owner, null)
    }

    private fun resolveOwner(ownerClass: Class<*>): Any? {
        val statics = ownerClass.declaredFields.filter {
            Modifier.isStatic(it.modifiers) && it.type == ownerClass
        }
        return if (statics.size == 1) {
            runCatching { statics.single().apply { isAccessible = true }.get(null) }.getOrNull()
        } else {
            runCatching {
                ownerClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            }.getOrNull()
        }
    }

    private fun validateBindings(
        params: Constructor<*>,
        elementClass: Class<*>,
        task: Constructor<*>?,
        factory: Method?,
        submit: Method,
        owner: Any,
        cachedCrossParams: Constructor<*>?
    ): Bindings? {
        val paramsTypes = params.parameterTypes
        if (paramsTypes.size != 4 || paramsTypes[0] != String::class.java ||
            paramsTypes[2] != Boolean::class.javaPrimitiveType || elementClass != paramsTypes[1]
        ) return null
        val legacyElement = elementClass.declaredConstructors.singleOrNull { constructor ->
            val p = constructor.parameterTypes
            p.size == 9 && p[0] == String::class.java && p[1] == String::class.java &&
                p[2] == String::class.java && p[3] == Boolean::class.javaPrimitiveType &&
                p[4] == Int::class.javaPrimitiveType && p[7] == Int::class.javaPrimitiveType
        }
        val modernElement = if (legacyElement == null) elementClass.declaredConstructors.singleOrNull { constructor ->
            val p = constructor.parameterTypes
            p.size == 7 && p[0] == String::class.java && p[1] == String::class.java &&
                p[2] == String::class.java && p[3] == Boolean::class.javaPrimitiveType &&
                p[4] == Int::class.javaPrimitiveType
        } else null
        val element = legacyElement ?: modernElement ?: return null
        val crossParams = if (legacyElement != null) null else
            cachedCrossParams ?: modernElement!!.parameterTypes[5].declaredConstructors.singleOrNull {
                it.parameterCount == 13
            }
        if (legacyElement == null && crossParams == null) return null
        val option = if (legacyElement != null) paramsTypes[3].declaredConstructors.singleOrNull {
            it.parameterCount == 1 && it.parameterTypes[0].isEnum
        } else null
        val gallery = if (option != null) option.parameterTypes[0].enumConstants?.singleOrNull {
            (it as? Enum<*>)?.name == "FromGallery"
        } else null
        if (legacyElement != null && (option == null || gallery == null)) return null
        val taskClass = factory?.returnType ?: task?.declaringClass ?: return null
        if (submit.parameterCount != 1 || !submit.parameterTypes[0].isAssignableFrom(taskClass) ||
            Modifier.isStatic(submit.modifiers)
        ) return null
        if (factory != null && (Modifier.isStatic(factory.modifiers) || task != null)) return null
        if (factory == null && !task!!.parameterTypes.contentEquals(arrayOf(params.declaringClass))) return null
        return Bindings(params, element, option, gallery, task, factory, submit, owner, crossParams).also {
            listOfNotNull(it.params, it.element, it.option, it.task, it.crossParams)
                .forEach { constructor -> constructor.isAccessible = true }
            listOfNotNull(it.factory, it.submit).forEach { method -> method.isAccessible = true }
        }
    }

    private fun newDefaultInstance(constructor: Constructor<*>): Any? = runCatching {
        val args: Array<Any?> = constructor.parameterTypes.map<Class<*>, Any?> { type ->
            when (type) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                Double::class.javaPrimitiveType -> 0.0
                Short::class.javaPrimitiveType -> 0.toShort()
                Byte::class.javaPrimitiveType -> 0.toByte()
                Char::class.javaPrimitiveType -> '\u0000'
                else -> null
            }
        }.toTypedArray()
        constructor.newInstance(*args)
    }.getOrNull()

    private fun saveCache(runtimeKey: String, api: Bindings) {
        DexMethodCache.saveConstructor(methodPrefs, runtimeKey, CACHE_PARAMS, api.params)
        DexMethodCache.saveConstructor(methodPrefs, runtimeKey, CACHE_ELEMENT, api.element)
        DexMethodCache.saveConstructor(methodPrefs, runtimeKey, CACHE_TASK, api.task)
        DexMethodCache.saveConstructor(methodPrefs, runtimeKey, CACHE_CROSS_PARAMS, api.crossParams)
        DexMethodCache.save(methodPrefs, runtimeKey, CACHE_FACTORY, api.factory)
        DexMethodCache.save(methodPrefs, runtimeKey, CACHE_SUBMIT, api.submit)
    }

    private fun clearCache(runtimeKey: String) {
        DexMethodCache.saveConstructor(methodPrefs, runtimeKey, CACHE_PARAMS, null)
        DexMethodCache.saveConstructor(methodPrefs, runtimeKey, CACHE_ELEMENT, null)
        DexMethodCache.saveConstructor(methodPrefs, runtimeKey, CACHE_TASK, null)
        DexMethodCache.saveConstructor(methodPrefs, runtimeKey, CACHE_CROSS_PARAMS, null)
        DexMethodCache.save(methodPrefs, runtimeKey, CACHE_FACTORY, null)
        DexMethodCache.save(methodPrefs, runtimeKey, CACHE_SUBMIT, null)
    }

    private data class Bindings(
        val params: Constructor<*>,
        val element: Constructor<*>,
        val option: Constructor<*>?,
        val gallery: Any?,
        val task: Constructor<*>?,
        val factory: Method?,
        val submit: Method,
        val owner: Any,
        val crossParams: Constructor<*>?
    )

    companion object {
        private const val TAG = "Hchat:LinkParse"
        private const val CACHE_PREFS = "Hchat_modern_video_sender_method_cache"
        private const val CACHE_PARAMS = "video_send_params_v1"
        private const val CACHE_ELEMENT = "video_send_element_v2"
        private const val CACHE_TASK = "video_send_task_v1"
        private const val CACHE_FACTORY = "video_send_factory_v2"
        private const val CACHE_CROSS_PARAMS = "video_send_cross_params_v2"
        private const val CACHE_SUBMIT = "video_send_submit_v1"
    }
}
