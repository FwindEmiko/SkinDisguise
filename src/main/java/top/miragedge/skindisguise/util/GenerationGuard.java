package top.miragedge.skindisguise.util;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 状态代号守卫。
 *
 * <p>每次「换戴 / 摘下」都会让该玩家的代号 +1；异步任务在真正写回之前必须
 * 校验代号仍是自己出发时的那一个，否则说明期间又发生了新的换戴/摘下，
 * 迟到的结果必须丢弃。这样快速连换时旧结果永远不会覆盖新状态。</p>
 *
 * <p>纯内存、无 Bukkit 依赖，可在任意线程调用。</p>
 */
public final class GenerationGuard {

    private final ConcurrentMap<UUID, Long> generations = new ConcurrentHashMap<>();

    /** 推进代号并返回新值（写操作发起时调用）。 */
    public long next(UUID id) {
        return generations.merge(id, 1L, Long::sum);
    }

    /** 当前代号是否仍等于异步任务出发时的代号。 */
    public boolean isCurrent(UUID id, long generation) {
        Long current = generations.get(id);
        return current != null && current == generation;
    }

    /** 玩家退出时清理。 */
    public void clear(UUID id) {
        generations.remove(id);
    }
}
