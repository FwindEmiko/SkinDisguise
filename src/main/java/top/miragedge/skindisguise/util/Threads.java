package top.miragedge.skindisguise.util;

import org.bukkit.Bukkit;

/**
 * 线程契约工具。
 *
 * <p>插件的硬约束：主线程只允许「读 Bukkit 对象 + 下发 profile / Tab 名」这类
 * 非阻塞调用；任何查询、解析、HTTP、数据库、SR API 都必须落在异步线程。
 * 一旦有人把阻塞逻辑放回主线程，{@link #requireOffMain(String)} 会立刻抛错，
 * 而不是让服务器悄悄掉刻。</p>
 */
public final class Threads {

    private Threads() {
    }

    /** 当前是否主线程（无服务器上下文时按非主线程处理，便于单元测试）。 */
    public static boolean isMainThread() {
        try {
            return Bukkit.isPrimaryThread();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 阻塞型操作入口自检：不允许在主线程执行。 */
    public static void requireOffMain(String operation) {
        if (isMainThread()) {
            throw new IllegalStateException(operation + " 不允许在主线程执行（会阻塞服务器主线程）");
        }
    }
}
