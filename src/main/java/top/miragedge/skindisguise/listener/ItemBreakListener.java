package top.miragedge.skindisguise.listener;

import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemBreakEvent;
import top.miragedge.skindisguise.util.HelmetStateChecker;

/**
 * 头盔耐久耗尽场景：头颅损坏消失 → 恢复原皮肤。
 * （玩家头颅默认无耐久，此监听为耐久类头颅/未来自定义物品兜底。）
 */
public final class ItemBreakListener implements Listener {

    private final HelmetStateChecker checker;

    public ItemBreakListener(HelmetStateChecker checker) {
        this.checker = checker;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemBreak(PlayerItemBreakEvent event) {
        if (event.getBrokenItem().getType() == Material.PLAYER_HEAD) {
            checker.scheduleCheck(event.getPlayer());
        }
    }
}
