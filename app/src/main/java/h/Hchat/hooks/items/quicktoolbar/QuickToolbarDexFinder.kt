package h.Hchat.hooks.items.quicktoolbar

import android.content.Context
import android.content.SharedPreferences
import h.Hchat.dexkit.DexCacheIdentity
import h.Hchat.dexkit.DexMethodCache
import h.Hchat.hooks.core.FeatureContext
import h.Hchat.utils.KavaReflector
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.FieldUsingType
import org.luckypray.dexkit.wrap.DexField

internal data class QuickToolbarTargets(
    val chatFooterClass: Class<*>,
    val appPanelClass: Class<*>,
    val appGridClass: Class<*>,
    val chatFooterAttachMethod: Method,
    val chatFooterDetachMethod: Method?,
    val chatFooterSetUserNameMethod: Method?,
    val chatFooterAppPanelField: Field,
    val appPanelInitMethod: Method?,
    val appPanelLoadConfigMethod: Method?,
    val appPanelRefreshMethod: Method?,
    val appPanelInitAppGridMethod: Method?,
    val appPanelGridWidthField: Field?,
    val appPanelGridHeightField: Field?,
    val appPanelIsMeasuredField: Field?
)

/**
 * Uses DexKit + [DexMethodCache] to resolve all obfuscated AppPanel members
 * without hardcoding obfuscated class, field, or method names.
 */
internal class QuickToolbarDexFinder(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    private val appContext: Context = context.hostContext().applicationContext ?: context.hostContext()
    private val classLoader: ClassLoader = context.hostClassLoader()
    private val prefs: SharedPreferences = DexMethodCache.prefs(appContext, CACHE_PREFS_NAME)

    fun resolve(): QuickToolbarTargets? {
        val chatFooterClass = KavaReflector.loadClass(CHAT_FOOTER_CLASS, classLoader) ?: run {
            logger("未找到 ChatFooter 类", null)
            return null
        }
        val appPanelClass = KavaReflector.loadClass(APP_PANEL_CLASS, classLoader) ?: run {
            logger("未找到 AppPanel 类", null)
            return null
        }
        val appGridClass = KavaReflector.loadClass(APP_GRID_CLASS, classLoader) ?: run {
            logger("未找到 AppGrid 类", null)
            return null
        }
        val attachMethod = findLifecycleMethod(chatFooterClass, "onAttachedToWindow") ?: run {
            logger("未找到 ChatFooter.onAttachedToWindow", null)
            return null
        }
        val detachMethod = findLifecycleMethod(chatFooterClass, "onDetachedFromWindow")
        val setUserNameMethod = KavaReflector.findMethodRecursive(
            chatFooterClass,
            "setUserName",
            String::class.java
        )
        val chatFooterAppPanelField = findFieldByType(chatFooterClass, appPanelClass) ?: run {
            logger("未在 ChatFooter 中定位到 AppPanel 字段", null)
            return null
        }

        val runtimeKey = DexMethodCache.runtimeKey(appContext, classLoader)
        val appPanelInitMethod = loadOrFindMethod(
            runtimeKey = runtimeKey,
            cacheKey = KEY_APP_PANEL_INIT,
            targetClass = appPanelClass,
            validator = { method ->
                !KavaReflector.isStatic(method) &&
                    method.returnType == Void.TYPE &&
                    method.parameterTypes.size == 1 &&
                    method.parameterTypes[0] == Integer.TYPE
            }
        ) {
            FindMethod().matcher(
                MethodMatcher()
                    .declaredClass(APP_PANEL_CLASS)
                    .returnType(Void.TYPE.name)
                    .paramTypes(Int::class.javaPrimitiveType!!.name)
                    .usingEqStrings("MicroMsg.AppPanel", "init: %s")
            )
        }

        val appPanelLoadConfigMethod = loadOrFindMethod(
            runtimeKey = runtimeKey,
            cacheKey = KEY_APP_PANEL_LOAD_CONFIG,
            targetClass = appPanelClass,
            validator = { method ->
                !KavaReflector.isStatic(method) &&
                    method.returnType == Void.TYPE &&
                    method.parameterTypes.isEmpty()
            }
        ) {
            FindMethod().matcher(
                MethodMatcher()
                    .declaredClass(APP_PANEL_CLASS)
                    .returnType(Void.TYPE.name)
                    .paramCount(0)
                    .usingEqStrings("disable lucky money", "disable remittance")
            )
        }

        val appPanelRefreshMethod = loadOrFindMethod(
            runtimeKey = runtimeKey,
            cacheKey = KEY_APP_PANEL_REFRESH,
            targetClass = appPanelClass,
            validator = { method ->
                !KavaReflector.isStatic(method) &&
                    method.returnType == Void.TYPE &&
                    method.parameterTypes.isEmpty()
            }
        ) {
            FindMethod().matcher(
                MethodMatcher()
                    .declaredClass(APP_PANEL_CLASS)
                    .returnType(Void.TYPE.name)
                    .paramCount(0)
                    .usingEqStrings("MicroMsg.AppPanel", "app panel refleshed: %s")
            )
        }

        val appPanelInitAppGridMethod = loadOrFindMethod(
            runtimeKey = runtimeKey,
            cacheKey = KEY_APP_PANEL_INIT_GRID,
            targetClass = appPanelClass,
            validator = { method ->
                KavaReflector.isStatic(method) &&
                    method.returnType == Void.TYPE &&
                    method.parameterTypes.size == 1 &&
                    method.parameterTypes[0] == appPanelClass
            }
        ) {
            FindMethod().matcher(
                MethodMatcher()
                    .declaredClass(APP_PANEL_CLASS)
                    .modifiers(Modifier.STATIC)
                    .returnType(Void.TYPE.name)
                    .paramTypes(APP_PANEL_CLASS)
                    .usingEqStrings("initAppGrid()", "mLastPageCount == pageCount! [%s:%s]")
            )
        }

        val measureFields = resolveMeasureFields(runtimeKey, appPanelClass)

        return QuickToolbarTargets(
            chatFooterClass = chatFooterClass,
            appPanelClass = appPanelClass,
            appGridClass = appGridClass,
            chatFooterAttachMethod = attachMethod,
            chatFooterDetachMethod = detachMethod,
            chatFooterSetUserNameMethod = setUserNameMethod,
            chatFooterAppPanelField = chatFooterAppPanelField,
            appPanelInitMethod = appPanelInitMethod,
            appPanelLoadConfigMethod = appPanelLoadConfigMethod,
            appPanelRefreshMethod = appPanelRefreshMethod,
            appPanelInitAppGridMethod = appPanelInitAppGridMethod,
            appPanelGridWidthField = measureFields?.widthField,
            appPanelGridHeightField = measureFields?.heightField,
            appPanelIsMeasuredField = measureFields?.isMeasuredField
        )
    }

    private data class MeasureFields(
        val widthField: Field,
        val heightField: Field,
        val isMeasuredField: Field
    )

    private fun resolveMeasureFields(runtimeKey: String, appPanelClass: Class<*>): MeasureFields? {
        val cachedWidth = loadField(runtimeKey, KEY_GRID_WIDTH_FIELD, appPanelClass, Integer.TYPE)
        val cachedHeight = loadField(runtimeKey, KEY_GRID_HEIGHT_FIELD, appPanelClass, Integer.TYPE)
        val cachedMeasured = loadField(runtimeKey, KEY_IS_MEASURED_FIELD, appPanelClass, java.lang.Boolean.TYPE)
        if (cachedWidth != null && cachedHeight != null && cachedMeasured != null) {
            return MeasureFields(cachedWidth, cachedHeight, cachedMeasured)
        }

        return runCatching {
            val onMeasureMethod = context.dexKitBridge().findMethod(
                FindMethod().matcher(
                    MethodMatcher()
                        .returnType(Void.TYPE.name)
                        .paramTypes(
                            Int::class.javaPrimitiveType!!.name,
                            Int::class.javaPrimitiveType!!.name
                        )
                        .usingEqStrings(
                            "MicroMsg.AppPanel",
                            "onMeasure width: %d, heigth:%d, isMeasured:%b, gridWidth:%d, gridHeight:%d"
                        )
                )
            ).firstOrNull() ?: return@runCatching null

            // Bytecode write order inside AppPanel's onMeasure listener (verified on 8.0.49 & 8.0.81):
            // 1. isMeasured = true (boolean)
            // 2. gridHeight = height (int)
            // 3. gridWidth = width (int)
            val appPanelWrites = onMeasureMethod.usingFields.filter { usage ->
                usage.usingType == FieldUsingType.Write &&
                    usage.field.declaredClassName == APP_PANEL_CLASS
            }
            val boolWrite = appPanelWrites.firstOrNull {
                it.field.typeName == java.lang.Boolean.TYPE.name
            }?.field ?: return@runCatching null
            val intWrites = appPanelWrites
                .filter { it.field.typeName == Integer.TYPE.name }
                .map { it.field }
                .distinctBy { it.descriptor }
            if (intWrites.size < 2) return@runCatching null

            val heightField = KavaReflector.accessible(intWrites[0].getFieldInstance(classLoader))
                ?: return@runCatching null
            val widthField = KavaReflector.accessible(intWrites[1].getFieldInstance(classLoader))
                ?: return@runCatching null
            val isMeasuredField = KavaReflector.accessible(boolWrite.getFieldInstance(classLoader))
                ?: return@runCatching null

            saveField(runtimeKey, KEY_GRID_WIDTH_FIELD, widthField)
            saveField(runtimeKey, KEY_GRID_HEIGHT_FIELD, heightField)
            saveField(runtimeKey, KEY_IS_MEASURED_FIELD, isMeasuredField)
            MeasureFields(widthField = widthField, heightField = heightField, isMeasuredField = isMeasuredField)
        }.onFailure {
            logger("定位 AppPanel 尺寸字段失败", it)
        }.getOrNull()
    }

    private fun loadOrFindMethod(
        runtimeKey: String,
        cacheKey: String,
        targetClass: Class<*>,
        validator: (Method) -> Boolean,
        finder: () -> FindMethod
    ): Method? {
        DexMethodCache.load(prefs, runtimeKey, classLoader, cacheKey)
            ?.takeIf { it.declaringClass == targetClass && validator(it) }
            ?.let { return KavaReflector.accessible(it) }

        val located = runCatching {
            context.dexKitBridge().findMethod(finder()).firstNotNullOfOrNull { data ->
                runCatching { data.getMethodInstance(classLoader) }.getOrNull()
                    ?.takeIf { it.declaringClass == targetClass && validator(it) }
            }
        }.onFailure {
            logger("DexKit 定位失败: $cacheKey", it)
        }.getOrNull()

        if (located != null) {
            val accessible = KavaReflector.accessible(located)
            DexMethodCache.save(prefs, runtimeKey, cacheKey, located)
            return accessible
        }
        DexMethodCache.clear(prefs, runtimeKey, cacheKey)
        return null
    }

    private fun loadField(
        runtimeKey: String,
        cacheKey: String,
        ownerClass: Class<*>,
        expectedType: Class<*>
    ): Field? {
        if (runtimeKey.isBlank()) return null
        val cachedRuntimeKey = prefs.getString(FIELD_CACHE_RUNTIME_KEY, "").orEmpty()
        if (!DexCacheIdentity.sameRuntime(cachedRuntimeKey, runtimeKey)) return null
        val descriptor = prefs.getString(cacheKey, "")?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { DexField(descriptor).getFieldInstance(classLoader) }
            .getOrNull()
            ?.takeIf { it.declaringClass == ownerClass && it.type == expectedType }
            ?.let(KavaReflector::accessible)
    }

    private fun saveField(runtimeKey: String, cacheKey: String, field: Field) {
        if (runtimeKey.isBlank()) return
        runCatching {
            val editor = prefs.edit()
            val cachedRuntimeKey = prefs.getString(FIELD_CACHE_RUNTIME_KEY, "").orEmpty()
            if (!DexCacheIdentity.sameRuntime(cachedRuntimeKey, runtimeKey)) {
                editor.clear()
            }
            editor
                .putString(FIELD_CACHE_RUNTIME_KEY, runtimeKey)
                .putString(cacheKey, field.toDexDescriptor())
                .apply()
        }
    }

    private fun findLifecycleMethod(clazz: Class<*>, name: String): Method? {
        return KavaReflector.findDeclaredMethod(clazz, name)
            ?.takeIf { it.returnType == Void.TYPE && it.parameterTypes.isEmpty() }
    }

    private fun findFieldByType(owner: Class<*>, targetType: Class<*>): Field? {
        var current: Class<*>? = owner
        while (current != null && current != Any::class.java) {
            val matches = KavaReflector.declaredFields(current).filter { field ->
                !KavaReflector.isStatic(field) && field.type == targetType
            }
            if (matches.size == 1) return KavaReflector.accessible(matches[0])
            if (matches.isNotEmpty()) return KavaReflector.accessible(matches.first())
            current = current.superclass
        }
        return null
    }

    private fun Field.toDexDescriptor(): String =
        "L${declaringClass.name.replace('.', '/')};->$name:${type.toDexType()}"

    private fun Class<*>.toDexType(): String {
        if (isPrimitive) {
            return when (this) {
                Void.TYPE -> "V"
                java.lang.Boolean.TYPE -> "Z"
                java.lang.Byte.TYPE -> "B"
                java.lang.Character.TYPE -> "C"
                java.lang.Short.TYPE -> "S"
                Integer.TYPE -> "I"
                java.lang.Long.TYPE -> "J"
                java.lang.Float.TYPE -> "F"
                java.lang.Double.TYPE -> "D"
                else -> "V"
            }
        }
        if (isArray) return name.replace('.', '/')
        return "L${name.replace('.', '/')};"
    }

    companion object {
        const val CHAT_FOOTER_CLASS = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
        const val APP_PANEL_CLASS = "com.tencent.mm.pluginsdk.ui.chat.AppPanel"
        const val APP_GRID_CLASS = "com.tencent.mm.pluginsdk.ui.chat.AppGrid"
        private const val CACHE_PREFS_NAME = "Hchat_quick_toolbar_dex_cache"
        private const val FIELD_CACHE_RUNTIME_KEY = "cache.key"
        private const val KEY_APP_PANEL_INIT = "app_panel_init"
        private const val KEY_APP_PANEL_LOAD_CONFIG = "app_panel_load_config"
        private const val KEY_APP_PANEL_REFRESH = "app_panel_refresh"
        private const val KEY_APP_PANEL_INIT_GRID = "app_panel_init_grid"
        private const val KEY_GRID_WIDTH_FIELD = "app_panel_grid_width_field"
        private const val KEY_GRID_HEIGHT_FIELD = "app_panel_grid_height_field"
        private const val KEY_IS_MEASURED_FIELD = "app_panel_is_measured_field"
    }
}
