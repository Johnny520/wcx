package com.Johnny.wcx.loader.compat

import com.Johnny.wcx.loader.abc.IHookBridge
import java.lang.reflect.Member

/**
 * legacy XC_MethodHook 兼容层：业务代码保持原有写法，
 * 底层统一走当前 flavor 的 IHookBridge（standard=libxposed API 102，legacy=API 82）。
 */
abstract class XC_MethodHook(val priority: Int = PRIORITY_DEFAULT) {

    protected open fun beforeHookedMethod(param: MethodHookParam) = Unit

    protected open fun afterHookedMethod(param: MethodHookParam) = Unit

    class MethodHookParam internal constructor(
        private val delegate: IHookBridge.IMemberHookParam,
    ) {
        val method: Member get() = delegate.member
        val thisObject: Any? get() = delegate.thisObject
        val args: Array<Any?> get() = delegate.args

        var result: Any?
            get() = delegate.result
            set(value) { delegate.result = value }

        var throwable: Throwable?
            get() = delegate.throwable
            set(value) { delegate.throwable = value }

        var extra: Any?
            get() = delegate.extra
            set(value) { delegate.extra = value }

        fun setResult(value: Any?) { delegate.result = value }
        fun getResult(): Any? = delegate.result
        fun setThrowable(error: Throwable?) { delegate.throwable = error }
        fun getThrowable(): Throwable? = delegate.throwable
        fun hasThrowable(): Boolean = delegate.throwable != null
    }

    open class Unhook internal constructor(
        private val handle: IHookBridge.MemberUnhookHandle,
    ) {
        fun unhook() = handle.unhook()
    }

    companion object {
        const val PRIORITY_LOWEST = -10000
        const val PRIORITY_HIGHEST = 10000
        const val PRIORITY_DEFAULT = 0
    }
}
