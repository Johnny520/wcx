package com.Johnny.wcx.loader.compat

import com.Johnny.wcx.loader.entry.common.ModuleLoader
import java.lang.reflect.Method

/** XposedHelpers 兼容实现：仅覆盖项目实际使用的查找/调用/hook 能力。 */
object XposedHelpers {

    @JvmStatic
    @JvmOverloads
    fun findClass(className: String, classLoader: ClassLoader? = null): Class<*> {
        val loader = classLoader ?: ModuleLoader.getHostClassLoader()
        return Class.forName(className, false, loader)
    }

    @JvmStatic
    fun findMethod(clazz: Class<*>, methodName: String, vararg parameterTypes: Class<*>): Method =
        clazz.getDeclaredMethod(methodName, *parameterTypes)

    @JvmStatic
    fun callMethod(obj: Any?, methodName: String, vararg args: Any?): Any? {
        require(obj != null) { "callMethod: thisObject 为 null" }
        val types = args.map { it?.javaClass ?: Any::class.java }.toTypedArray()
        val method = runCatching { findMethod(obj.javaClass, methodName, *types) }.getOrElse {
            obj.javaClass.methods.firstOrNull { it.name == methodName && it.parameterCount == args.size }
                ?: throw it
        }
        method.isAccessible = true
        return method.invoke(obj, *args)
    }

    /**
     * 支持两种 legacy 形式：
     * (Class, name, Class.../String..., XC_MethodHook)
     * (String, ClassLoader, name, Class.../String..., XC_MethodHook)
     */
    @JvmStatic
    fun findAndHookMethod(vararg args: Any?): XC_MethodHook.Unhook {
        require(args.size >= 3) { "findAndHookMethod 参数不足" }
        val callback = args.last() as? XC_MethodHook
            ?: error("findAndHookMethod 最后一项必须是 XC_MethodHook")
        val rest = args.dropLast(1)
        val (clazz, methodName, rawTypes) = when {
            rest[0] is Class<*> && rest[1] is String ->
                Triple(rest[0] as Class<*>, rest[1] as String, rest.drop(2))
            rest[0] is String && rest[1] is ClassLoader && rest[2] is String ->
                Triple(findClass(rest[0] as String, rest[1] as ClassLoader), rest[2] as String, rest.drop(3))
            rest[0] is String && rest[1] is String ->
                Triple(findClass(rest[0] as String, null), rest[1] as String, rest.drop(2))
            else -> error("findAndHookMethod 参数格式不受支持")
        }
        val types = rawTypes.map { t ->
            when (t) {
                is Class<*> -> t
                is String -> findClass(t, clazz.classLoader)
                else -> error("findAndHookMethod 参数类型无效: $t")
            }
        }.toTypedArray()
        return XposedBridge.hookMethod(clazz.getDeclaredMethod(methodName, *types), callback)
    }
}
