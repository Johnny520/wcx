package com.Johnny.wcx.loader.compat

abstract class XC_MethodReplacement(priority: Int = PRIORITY_DEFAULT) : XC_MethodHook(priority) {

    abstract fun replaceHookedMethod(param: MethodHookParam): Any?

    final override fun beforeHookedMethod(param: MethodHookParam) {
        param.result = replaceHookedMethod(param)
    }
}
