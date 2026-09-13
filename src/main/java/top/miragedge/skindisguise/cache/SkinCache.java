package top.miragedge.skindisguise.cache;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.skin.SkinData;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

/**
 * 纹理查询缓存（三级）：
 *
 * 1. positive — 成功结果缓存（容量/过期时间见 config.yml）
 * 2. negative — 确定失败（查无此人/无纹理）缓存（避免对不存在的头颅反复请求 API）
 * 3. inFlight — 进行中的查询合并（同一头颅并发装备只发一次请求）
 *
 * 线程安全：positive/negative 为 Guava Cache（线程安全）；
 * inFlight 为 ConcurrentHashMap（原子合并）。缓存键由 HeadOwner.fingerprint() 生成。
 */
public final class SkinCache {

    private final SkinDisguise plugin;

    private volatile Cache<String, SkinData> positive;
    private volatile Cache<String, Boolean> negative;
    private final ConcurrentMap<String, CompletableFuture<SkinData>> inFlight = new ConcurrentHashMap<>();

    public SkinCache(SkinDisguise plugin) {
        this.plugin = plugin;
        rebuild();
    }

    /** 按当前配置重建缓存（reload 时调用；进行中请求会被取消清理）。 */
    public void rebuild() {
        clearInFlight();
        int size = Math.max(1, plugin.getSkinCacheSize());
        positive = CacheBuilder.newBuilder()
                .maximumSize(size)
                .expireAfterWrite(Duration.ofHours(plugin.getSkinCacheExpireHours()))
                .build();
        negative = CacheBuilder.newBuilder()
                .maximumSize(size)
                .expireAfterWrite(Duration.ofMinutes(plugin.getNegativeCacheMinutes()))
                .build();
    }

    /** 插件禁用时清理所有进行中请求，避免 future 永久悬挂。 */
    public void clearInFlight() {
        for (CompletableFuture<SkinData> future : inFlight.values()) {
            future.completeExceptionally(new CancellationException("SkinDisguise 缓存已重建/插件已禁用"));
        }
        inFlight.clear();
    }

    public SkinData getPositive(String key) {
        SkinData data = positive.getIfPresent(key);
        if (data != null) {
            negative.invalidate(key);
        }
        return data;
    }

    public void putPositive(String key, SkinData data) {
        if (data == null) {
            return;
        }
        positive.put(key, data);
        negative.invalidate(key);
    }

    public boolean isNegative(String key) {
        return negative.getIfPresent(key) != null;
    }

    public void markNegative(String key) {
        negative.put(key, Boolean.TRUE);
    }

    public CompletableFuture<SkinData> getInFlight(String key) {
        return inFlight.get(key);
    }

    /** 原子合并进行中的查询：同 key 并发只会创建一个 future。 */
    public CompletableFuture<SkinData> computeIfAbsentInFlight(String key, Supplier<CompletableFuture<SkinData>> supplier) {
        return inFlight.computeIfAbsent(key, ignored -> supplier.get());
    }

    public void removeInFlight(String key) {
        inFlight.remove(key);
    }
}
