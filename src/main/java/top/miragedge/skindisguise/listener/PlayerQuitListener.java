package top.miragedge.skindisguise.listener;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.util.HelmetStateChecker;

/**
 * 玩家退出清理：
 * setPlayerProfile 只影响在线会话，重新登录后皮肤由
 * SkinsRestorer / 原版登录流程重新下发，因此退出时只需
 * 清理内存状态（无需恢复皮肤），避免内存泄漏。
 */
public final class PlayerQuitListener implements Listener {

    private final SkinDisguise plugin;
    private final HelmetStateChecker checker;

    public PlayerQuitListener(SkinDisguise plugin, HelmetStateChecker checker) {
        this.plugin = plugin;
        this.checker = checker;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        plugin.getDisguiseManager().handleQuit(event.getPlayer().getUniqueId());
        checker.handleQuit(event.getPlayer().getUniqueId());
    }
}
