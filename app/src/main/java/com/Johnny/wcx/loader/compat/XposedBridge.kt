package com.Johnny.wcx.loader.compat

import com.Johnny.wcx.loader.abc.IHookBridge
import com.Johnny.wcx.loader.entry.common.ModuleLoader
import com.Johnny.wcx.utils.WeLogger
import java.lang.reflect.Constructor
import java.lang.reflect.Member
import java.lang.reflect.Method

internal fun requireHookBridge(): IHookBridge =
    ModuleLoader.getHookBridge()
        ?: error("HookBridge 尚未初始化，无法安装 hook")

internal fun wrapCallback(callback: XC_MethodHook): IHookBridge.IMemberHookCallback =
    object : IHookBridge.IMemberHookCallback {
        override fun beforeHookedMember(param: IHookBridge.IMemberHookParam) {
            val p = XC_MethodHook.MethodHookParam(param, true)
            callback.dispatchBefore(p)
            p.syncToDelegate(true)
        }
        override fun afterHookedMember(param: IHookBridge.IMemberHookParam) {
            val p = XC_MethodHook.MethodHookParam(param, false)
            callback.dispatchAfter(p)
            p.syncToDelegate(false)
        }
    }

/** XposedBridge 兼容实现：全部 API 转发到当前 flavor 的 IHookBridge。 */
object XposedBridge {

    private const val TAG = "XposedCompat"

    @JvmStatic
    fun hookMethod(method: Member, callback: XC_MethodHook): XC_MethodHook.Unhook {
        val handle = requireHookBridge().hookMethod(method, wrapCallback(callback), callback.priority)
        return XC_MethodHook.Unhook(handle)
    }

    @JvmStatic
    fun hookAllMethods(
        clazz: Class<*>,
        methodName: String,
        callback: XC_MethodHook,
    ): Set<XC_MethodHook.Unhook> {
        val bridge = requireHookBridge()
        val result = LinkedHashSet<XC_MethodHook.Unhook>()
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            for (method in current.declaredMethods) {
                if (method.name != methodName) continue
                val handle = runCatching {
                    bridge.hookMethod(method, wrapCallback(callback), callback.priority)
                }.getOrElse {
                    WeLogger.w(TAG, "hookAllMethods 跳过 ${current.name}.$methodName：${it.message}")
                    continue
                }
                result += XC_MethodHook.Unhook(handle)
            }
            current = current.superclass
        }
        return result
    }

    @JvmStatic
    fun hookAllConstructors(
        clazz: Class<*>,
        callback: XC_MethodHook,
    ): Set<XC_MethodHook.Unhook> {
        val bridge = requireHookBridge()
        val result = LinkedHashSet<XC_MethodHook.Unhook>()
        for (ctor in clazz.declaredConstructors) {
            val handle = runCatching {
                bridge.hookMethod(ctor, wrapCallback(callback), callback.priority)
            }.getOrElse {
                WeLogger.w(TAG, "hookAllConstructors 跳过 ${clazz.name}：${it.message}")
                continue
            }
            result += XC_MethodHook.Unhook(handle)
        }
        return result
    }

    @JvmStatic
    fun invokeOriginalMethod(
        method: Member?,
        thisObject: Any?,
        args: Array<Any?>?,
    ): Any? {
        val m = method as? Method ?: error("invokeOriginalMethod 仅支持 Method：$method")
        return requireHookBridge().invokeOriginalMethod(m, thisObject, args ?: emptyArray())
    }

    @JvmStatic
    fun log(text: String) = WeLogger.i(TAG, text)

    @JvmStatic
    fun log(error: Throwable) = WeLogger.e(TAG, "XposedBridge.log", error)

    @JvmStatic
    fun getXposedVersion(): Int = requireHookBridge().apiLevel

    @JvmStatic
    fun deoptimize(method: Member): Boolean = requireHookBridge().deoptimize(method)
}
