package top.miragedge.skindisguise.listener;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.inventory.ItemStack;
import top.miragedge.skindisguise.util.HelmetStateChecker;

/**
 * 发射器给玩家穿上头颅的场景。
 * 发射器会在事件处理期间完成装备，因此延迟 1 tick 检查
 * 发射口附近玩家的头盔栏实际状态。
 */
public final class BlockDispenseListener implements Listener {

    private static final double EQUIP_RANGE = 4.0D;

    private final HelmetStateChecker checker;

    public BlockDispenseListener(HelmetStateChecker checker) {
        this.checker = checker;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        ItemStack item = event.getItem();
        if (item == null || item.getType() != Material.PLAYER_HEAD) {
            return;
        }
        Location center = event.getBlock().getLocation().add(0.5, 0.5, 0.5);
        if (center.getWorld() == null) {
            return;
        }
        for (Entity entity : center.getWorld().getNearbyEntities(center, EQUIP_RANGE, EQUIP_RANGE, EQUIP_RANGE)) {
            if (entity instanceof Player player) {
                checker.scheduleCheck(player);
            }
        }
    }
}
