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
        /**
         * before 阶段的「未改写」哨兵。libxposed 桥的 result setter 会触发 skipOriginal，
         * 因此必须区分「回调没有设置 result」与「回调显式设置了 result = null」。
         */
        private static final Object UNSET = new Object();
        private static final Throwable THROWABLE_UNSET = new Throwable("unset");

        public Member method;
        public Object thisObject;
        public Object[] args;
        public Object result;
        public Throwable throwable;

        private final IHookBridge.IMemberHookParam delegate;
        private final Object initialResult;
        private final Throwable initialThrowable;

        MethodHookParam(IHookBridge.IMemberHookParam delegate, boolean isBefore) {
            this.delegate = delegate;
            this.method = delegate.getMember();
            this.thisObject = delegate.getThisObject();
            this.args = delegate.getArgs();
            if (isBefore) {
                this.result = UNSET;
                this.throwable = THROWABLE_UNSET;
                this.initialResult = UNSET;
                this.initialThrowable = THROWABLE_UNSET;
            } else {
                this.result = delegate.getResult();
                this.throwable = delegate.getThrowable();
                this.initialResult = this.result;
                this.initialThrowable = this.throwable;
            }
        }

        void syncToDelegate(boolean isBefore) {
            if (isBefore) {
                if (result != UNSET) delegate.setResult(result);
                if (throwable != THROWABLE_UNSET) delegate.setThrowable(throwable);
            } else {
                if (result != initialResult) delegate.setResult(result);
                if (throwable != initialThrowable) delegate.setThrowable(throwable);
            }
        }

        public Object getResult() {
            return result == UNSET ? null : result;
        }

        public void setResult(Object value) {
            this.result = value;
        }

        public Throwable getThrowable() {
            return throwable == THROWABLE_UNSET ? null : throwable;
        }

        public void setThrowable(Throwable error) {
            this.throwable = error;
        }

        public boolean hasThrowable() {
            return throwable != THROWABLE_UNSET && throwable != null;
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
