package top.miragedge.skindisguise.skin;

import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.cache.SkinCache;
import top.miragedge.skindisguise.integration.FloodgateIntegration;
import top.miragedge.skindisguise.integration.SkinsRestorerIntegration;
import top.miragedge.skindisguise.skin.SkinExtractor.HeadOwner;
import top.miragedge.skindisguise.skin.SkinExtractor.RawTextures;
import top.miragedge.skindisguise.util.Threads;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;

/**
 * 无纹理头颅的异步纹理解析器。
 *
 * 解析顺序：
 * 1. 缓存（成功/确定失败/进行中合并）
 * 2. SkinsRestorer 在线 → 走 SR 的 Mojang 连接（自带代理/重试配置）
 * 3. 自有 HTTP：Mojang 会话服务器
 * 4. 第三方兜底（Crafatar，可配置关闭，且会先校验可达性）
 *
 * 所有网络操作在异步线程执行，结果通过 CompletableFuture 回调，
 * 由调用方切回主线程应用。全局信号量限制并发查询，避免请求风暴。
 */
public final class SkinResolver {

    /** 查询失败信号。permanent=true 表示确定查无此人/无纹理，应进入失败缓存；false 表示瞬时故障。 */
    public static final class SkinLookupException extends Exception {
        private final boolean permanent;

        public SkinLookupException(String message) {
            this(message, false);
        }

        public SkinLookupException(String message, boolean permanent) {
            super(message);
            this.permanent = permanent;
        }

        public boolean isPermanent() {
            return permanent;
        }
    }

    private final SkinDisguise plugin;
    private volatile Semaphore lookupPermits;
    private volatile RemoteSkinFetcher fetcher;

    public SkinResolver(SkinDisguise plugin) {
        this.plugin = plugin;
        this.lookupPermits = new Semaphore(Math.max(1, plugin.getMaxConcurrentLookups()));
    }

    /**
     * 异步解析头颅主人的皮肤纹理。
     * 同一主人的并发查询会被合并为一次请求；确定失败会进失败缓存，瞬时失败只取消本次。
     */
    public CompletableFuture<SkinData> resolve(HeadOwner owner) {
        if (owner == null) {
            return CompletableFuture.failedFuture(new SkinLookupException("解析目标为空"));
        }
        String key = SkinResolver.cacheKey(owner);
        SkinCache cache = plugin.getSkinCache();

        SkinData cached = cache.getPositive(key);
        if (cached != null) {
            return CompletableFuture.completedFuture(cached);
        }
        if (cache.isNegative(key)) {
            return CompletableFuture.failedFuture(new SkinLookupException("该头颅最近查询失败，结果已缓存", true));
        }

        CompletableFuture<SkinData> inFlight = cache.computeIfAbsentInFlight(key, () -> {
            CompletableFuture<SkinData> future = new CompletableFuture<>();
            scheduleLookup(key, owner, future);
            return future;
        });
        return inFlight;
    }

    /**
     * 已拿到原始纹理（在线玩家 profile、头颅自带 textures）时走快路径：
     * 不做任何网络查询，只把 base64/JSON 解码放到异步线程。
     */
    public CompletableFuture<SkinData> resolve(RawTextures raw) {
        if (raw == null) {
            return CompletableFuture.failedFuture(new SkinLookupException("纹理数据为空"));
        }
        CompletableFuture<SkinData> future = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                future.complete(SkinExtractor.decode(raw));
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });
        return future;
    }

    /**
     * 只查 SkinsRestorer 皮肤库（本地数据库，不联网），用于关闭远程查询时的恢复路径。
     * 同样在异步线程执行，主线程不碰 SR 存储。
     */
    public CompletableFuture<SkinData> resolveStored(HeadOwner owner) {
        if (owner == null) {
            return CompletableFuture.failedFuture(new SkinLookupException("解析目标为空"));
        }
        CompletableFuture<SkinData> future = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                Threads.requireOffMain("SkinResolver.resolveStored");
                SkinData stored = owner.name() == null || owner.name().isBlank()
                        ? null : SkinsRestorerIntegration.lookupStoredSkin(owner.name());
                if (stored == null) {
                    future.completeExceptionally(new SkinLookupException("SR 皮肤库无记录", true));
                    return;
                }
                future.complete(stored);
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });
        return future;
    }

    /** 有在线玩家 profile 快照时优先用它，避免一次网络查询。 */
    public CompletableFuture<SkinData> resolve(HeadOwner owner, RawTextures onlineHint) {
        if (onlineHint != null) {
            return resolve(onlineHint);
        }
        return resolve(owner);
    }

    private void scheduleLookup(String key, HeadOwner owner, CompletableFuture<SkinData> future) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean acquired = false;
            try {
                Threads.requireOffMain("SkinResolver.fetch");
                lookupPermits.acquire();
                acquired = true;
                SkinData data = fetch(owner);
                if (data == null) {
                    throw new SkinLookupException("未查询到可用的皮肤纹理");
                }
                plugin.getSkinCache().putPositive(key, data);
                future.complete(data);
            } catch (Throwable throwable) {
                boolean permanent = throwable instanceof SkinLookupException && ((SkinLookupException) throwable).isPermanent();
                if (permanent) {
                    plugin.getSkinCache().markNegative(key);
                }
                future.completeExceptionally(throwable);
            } finally {
                if (acquired) {
                    lookupPermits.release();
                }
                plugin.getSkinCache().removeInFlight(key);
            }
        });

        // 超时兜底：防止 SR/网络底层卡死导致 future 永久悬挂
        long timeoutTicks = Math.max(1, plugin.getLookupTimeoutMs() / 50 + 1);
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (!future.isDone()) {
                future.completeExceptionally(new SkinLookupException("纹理查询超时"));
                plugin.getSkinCache().removeInFlight(key);
            }
        }, timeoutTicks);
    }

    /** 缓存键：优先 UUID，否则名称（不区分大小写）。 */
    public static String cacheKey(HeadOwner owner) {
        return owner == null ? "none" : owner.fingerprint();
    }

    private SkinData fetch(HeadOwner owner) throws SkinLookupException {
        Threads.requireOffMain("SkinResolver.fetch");

        // 0. 离线服：SR 皮肤库里通常已经存着玩家自己的皮肤（先查库，省一次 Mojang 往返）
        if (owner.name() != null && !owner.name().isBlank()) {
            try {
                SkinData stored = SkinsRestorerIntegration.lookupStoredSkin(owner.name());
                if (stored != null) {
                    return stored;
                }
            } catch (Throwable ignored) {
                // SR 不可用/查询失败 → 继续走后面的链路
            }
        }

        // 1. 基岩版 UUID 不是 Mojang UUID，只能走 SR 皮肤库（上面已尝试）
        if (FloodgateIntegration.isBedrockUuid(owner.uuid())) {
            throw new SkinLookupException("基岩版玩家皮肤不可用（非 Mojang UUID，且 SR 皮肤库无记录）", false);
        }

        // 1. SkinsRestorer 在线时优先走 SR 的 Mojang 连接
        if (SkinsRestorerIntegration.isAvailable()) {
            try {
                SkinData viaSr = SkinsRestorerIntegration.lookupSkin(owner);
                if (viaSr != null) {
                    return viaSr;
                }
            } catch (Throwable ignored) {
                // SR 查询失败 → 继续走自有 HTTP，不因 SR 问题中断伪装
            }
        }

        // 2. 自有 HTTP：Mojang 会话服务器
        boolean httpNotFound = false;
        RemoteSkinFetcher http = fetcher();
        if (owner.uuid() != null) {
            RemoteSkinFetcher.LookupResult byUuid = http.fetchByUuid(owner.uuid());
            if (byUuid.skin().isPresent()) {
                return byUuid.skin().get();
            }
            httpNotFound = byUuid.notFound();
        } else {
            RemoteSkinFetcher.LookupResult byName = http.fetchByName(owner.name());
            if (byName.skin().isPresent()) {
                return byName.skin().get();
            }
            httpNotFound = byName.notFound();
        }

        // 3. 第三方兜底（需要 UUID）
        if ("crafatar".equalsIgnoreCase(plugin.getFallbackProvider()) && owner.uuid() != null) {
            Optional<SkinData> fallback = http.fetchViaCrafatar(owner.uuid(), owner.name());
            if (fallback.isPresent()) {
                return fallback.get();
            }
        }

        if (httpNotFound) {
            throw new SkinLookupException("未找到该名称/UUID 的皮肤", true);
        }
        return null;
    }

    private RemoteSkinFetcher fetcher() {
        RemoteSkinFetcher current = fetcher;
        if (current == null) {
            synchronized (this) {
                if (fetcher == null) {
                    fetcher = createFetcher();
                }
                current = fetcher;
            }
        }
        return current;
    }

    /** reload 时调用：按新的超时配置重建 HTTP 客户端并更新并发上限。 */
    public void refresh() {
        synchronized (this) {
            fetcher = createFetcher();
            lookupPermits = new Semaphore(Math.max(1, plugin.getMaxConcurrentLookups()));
        }
    }

    private RemoteSkinFetcher createFetcher() {
        return new RemoteSkinFetcher(Duration.ofMillis(plugin.getLookupTimeoutMs()), plugin.getLogger());
    }
}
