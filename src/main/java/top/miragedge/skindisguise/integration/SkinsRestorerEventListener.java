package top.miragedge.skindisguise.integration;

import org.bukkit.entity.Player;
import top.miragedge.skindisguise.SkinDisguise;

/**
 * SR 皮肤应用事件的防御性订阅：
 *
 * SR 会在换世界/传送/手动 /skin 等时机重新应用玩家皮肤，
 * 覆盖我们的伪装。这里监听 SR 的 SkinApplyEvent，若玩家仍处于
 * 伪装状态，则下一 tick 重新断言伪装（reapplyDisguise）。
 *
 * 注意：removeDisguise 会先清空伪装状态再调用 SR 恢复，
 * 因此自身的恢复流程不会触发此处的重新断言，不会形成循环。
 *
 * 兼容性：SR API 类缺失（如 SR14/未来 SR16）时，lambda 创建点可能
 * 直接抛 NoClassDefFoundError，因此整个订阅流程（含 lambda 创建）都
 * 包在 try/catch 中，保证软依赖降级不导致插件启用失败。
 */
public final class SkinsRestorerEventListener {

    private SkinsRestorerEventListener() {
    }

    public static void register(SkinDisguise plugin) {
        try {
            if (!SkinsRestorerIntegration.isAvailable()) {
                return;
            }
            boolean subscribed = SkinsRestorerIntegration.subscribeSkinApply(plugin, event -> {
                try {
                    Object raw = event.getPlayer(Player.class);
                    if (!(raw instanceof Player player)) {
                        return;
                    }
                    if (!plugin.getDisguiseManager().isDisguised(player.getUniqueId())) {
                        return;
                    }
                    // 直接取消 SR 皮肤应用，避免覆盖伪装（代理端 /skin 经 proxyMode API 也会走到这里）
                    try {
                        event.setCancelled(true);
                    } catch (Throwable ignoredCancel) {
                        // 旧版本无 setCancelled 时忽略
                    }
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        if (plugin.isEnabled() && player.isOnline()) {
                            plugin.getDisguiseManager().reapplyDisguise(player);
                        }
                    });
                } catch (Throwable ignored) {
                    // 事件结构不兼容时静默忽略，不影响核心功能
                }
            });
            if (subscribed) {
                plugin.getLogger().info("SkinsRestorer 集成已启用：恢复交由 SR 处理，并自动防御 SR 皮肤刷新覆盖伪装。");
            }
        } catch (Throwable throwable) {
            plugin.getLogger().warning("SkinsRestorer 事件订阅失败（API 版本可能过低），皮肤自动刷新兼容已停用。");
        }
    }
}
