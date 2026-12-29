package h.Hchat.dexkit;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.DexKitCacheBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindField;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.FieldDataList;
import org.luckypray.dexkit.result.MethodDataList;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DexKit 2.3.1 官方空闲回收托管桥接。
 *
 * <p>2.2.0 idle 定制版的 {@code DexKitBridge.createManaged(apkPath, idleTimeout)} 在 2.3.1
 * 中已由 {@link DexKitCacheBridge} / {@link DexKitCacheBridge.RecyclableBridge} 取代：
 * 查询结果按需加载，连续空闲超过 idleTimeout 后由 native reaper 释放分析资源，
 * 下次查询自动重建。DexFinder 与 DexBridgeHolder 只使用 findClass / findMethod，
 * 因此在这里用同签名包装，保持原有长期引用契约不变，同时恢复空闲释放能力。
 */
public final class DexKitQueryBridge {

    private final DexKitCacheBridge.RecyclableBridge recyclable;
    private final DexKitBridge direct;

    private static final Object CACHE_INIT_LOCK = new Object();
    private static volatile boolean cacheInitialized = false;

    /** DexKit 2.3.1 要求先 init(cache) 才能 create，否则抛 Wrapper must be init(cache) first。 */
    private static void ensureCacheInit() {
        if (cacheInitialized) return;
        synchronized (CACHE_INIT_LOCK) {
            if (cacheInitialized) return;
            try {
                DexKitCacheBridge.init(new MemoryCache());
            } catch (IllegalStateException ignored) {
                // 已由其它入口初始化过
            }
            cacheInitialized = true;
        }
    }

    /** 进程内缓存实现：不落盘，避免微信升级后命中旧 dex 查询结果。 */
    private static final class MemoryCache implements DexKitCacheBridge.Cache {
        private final Map<String, String> strings = new ConcurrentHashMap<>();
        private final Map<String, List<String>> lists = new ConcurrentHashMap<>();

        @Override
        public String getString(String key, String defaultValue) {
            return strings.getOrDefault(key, defaultValue);
        }

        @Override
        public void putString(String key, String value) {
            if (value == null) strings.remove(key);
            else strings.put(key, value);
        }

        @Override
        public List<String> getStringList(String key, List<String> defaultValue) {
            return lists.getOrDefault(key, defaultValue);
        }

        @Override
        public void putStringList(String key, List<String> value) {
            if (value == null) lists.remove(key);
            else lists.put(key, new ArrayList<>(value));
        }

        @Override
        public void remove(String key) {
            strings.remove(key);
            lists.remove(key);
        }

        @Override
        public Collection<String> getAllKeys() {
            Set<String> keys = new HashSet<>(strings.keySet());
            keys.addAll(lists.keySet());
            return keys;
        }

        @Override
        public void clearAll() {
            strings.clear();
            lists.clear();
        }
    }

    /** 官方空闲回收托管：连续空闲超过 idleTimeout 后释放 native 资源，下次查询自动重建。 */
    public DexKitQueryBridge(String appTag, String apkPath) {
        ensureCacheInit();
        this.recyclable = DexKitCacheBridge.create(appTag, apkPath);
        this.direct = null;
    }

    /** 兼容包装：复用外部已持有的标准 DexKitBridge（不额外占用 native 资源）。 */
    public static DexKitQueryBridge from(DexKitBridge direct) {
        return new DexKitQueryBridge(direct);
    }

    private DexKitQueryBridge(DexKitBridge direct) {
        this.recyclable = null;
        this.direct = direct;
    }

    public ClassDataList findClass(final FindClass query) {
        if (direct != null) return direct.findClass(query);
        final ClassDataList[] out = new ClassDataList[1];
        recyclable.withBridge(new DexKitCacheBridge.RecyclableBridge.BridgeFunction() {
            @Override
            public void apply(DexKitBridge bridge) {
                out[0] = bridge.findClass(query);
            }
        });
        return out[0];
    }

    public MethodDataList findMethod(final FindMethod query) {
        if (direct != null) return direct.findMethod(query);
        final MethodDataList[] out = new MethodDataList[1];
        recyclable.withBridge(new DexKitCacheBridge.RecyclableBridge.BridgeFunction() {
            @Override
            public void apply(DexKitBridge bridge) {
                out[0] = bridge.findMethod(query);
            }
        });
        return out[0];
    }

    public FieldDataList findField(final FindField query) {
        if (direct != null) return direct.findField(query);
        final FieldDataList[] out = new FieldDataList[1];
        recyclable.withBridge(new DexKitCacheBridge.RecyclableBridge.BridgeFunction() {
            @Override
            public void apply(DexKitBridge bridge) {
                out[0] = bridge.findField(query);
            }
        });
        return out[0];
    }

    public int getDexNum() {
        if (direct != null) return direct.getDexNum();
        final int[] out = new int[1];
        recyclable.withBridge(new DexKitCacheBridge.RecyclableBridge.BridgeFunction() {
            @Override
            public void apply(DexKitBridge bridge) {
                out[0] = bridge.getDexNum();
            }
        });
        return out[0];
    }

    public boolean isRetired() {
        return direct == null && recyclable.isRetired();
    }

    public void close() {
        if (direct == null) recyclable.close();
    }
}
