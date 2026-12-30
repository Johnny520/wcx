package com.Johnny.wcx.loader.compat;

import com.Johnny.wcx.loader.abc.IHookBridge;

import java.lang.reflect.Member;
import java.util.HashMap;
import java.util.Map;

/**
 * legacy XC_MethodHook 兼容类。
 *
 * 用 Java 实现而非 Kotlin，是为了保留与 legacy Xposed API 一致的平台类型
 * （thisObject / args / result 可空性不强制）以及 public 字段访问方式，
 * 使 180+ 个业务文件无需修改调用写法即可运行在 libxposed API 102 之上。
 */
public abstract class XC_MethodHook {

    public static final int PRIORITY_LOWEST = -10000;
    public static final int PRIORITY_HIGHEST = 10000;
    public static final int PRIORITY_DEFAULT = 0;

    private final int priority;

    protected XC_MethodHook() {
        this(PRIORITY_DEFAULT);
    }

    protected XC_MethodHook(int priority) {
        this.priority = priority;
    }

    public final int getPriority() {
        return priority;
    }

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    void dispatchBefore(MethodHookParam param) throws Throwable {
        beforeHookedMethod(param);
    }

    void dispatchAfter(MethodHookParam param) throws Throwable {
        afterHookedMethod(param);
    }

    public static class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;
        public Object result;
        public Throwable throwable;

        private final IHookBridge.IMemberHookParam delegate;

        MethodHookParam(IHookBridge.IMemberHookParam delegate) {
            this.delegate = delegate;
            syncFromDelegate();
        }

        void syncFromDelegate() {
            this.method = delegate.getMember();
            this.thisObject = delegate.getThisObject();
            this.args = delegate.getArgs();
            this.result = delegate.getResult();
            this.throwable = delegate.getThrowable();
        }

        void syncToDelegate() {
            delegate.setResult(this.result);
            delegate.setThrowable(this.throwable);
        }

        public Object getResult() {
            return result;
        }

        public void setResult(Object value) {
            this.result = value;
        }

        public Throwable getThrowable() {
            return throwable;
        }

        public void setThrowable(Throwable error) {
            this.throwable = error;
        }

        public boolean hasThrowable() {
            return throwable != null;
        }

        @SuppressWarnings("unchecked")
        public void setObjectExtra(String key, Object value) {
            Map<String, Object> map = (Map<String, Object>) delegate.getExtra();
            if (map == null) {
                map = new HashMap<>();
                delegate.setExtra(map);
            }
            map.put(key, value);
        }

        @SuppressWarnings("unchecked")
        public Object getObjectExtra(String key) {
            Map<String, Object> map = (Map<String, Object>) delegate.getExtra();
            return map == null ? null : map.get(key);
        }
    }

    public static class Unhook {
        private final IHookBridge.MemberUnhookHandle handle;

        Unhook(IHookBridge.MemberUnhookHandle handle) {
            this.handle = handle;
        }

        public void unhook() {
            handle.unhook();
        }
    }
}
