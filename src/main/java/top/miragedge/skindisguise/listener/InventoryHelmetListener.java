package top.miragedge.skindisguise.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import top.miragedge.skindisguise.util.HelmetStateChecker;

/**
 * 物品栏操作兜底监听：
 * - InventoryClickEvent：点击放置 / shift 移动 / 快捷栏数字键交换头颅到头盔栏
 * - InventoryDragEvent：拖拽头颅到头盔栏
 * - InventoryCloseEvent：关闭物品栏时游标物品回背包等残留变动
 *
 * 所有事件统一 scheduleCheck：1 tick 后读取头盔栏实际状态，
 * 检查本身有去重合并，点击频率不会造成性能问题。
 */
public final class InventoryHelmetListener implements Listener {

    private final HelmetStateChecker checker;

    public InventoryHelmetListener(HelmetStateChecker checker) {
        this.checker = checker;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            checker.scheduleCheck(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            checker.scheduleCheck(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            checker.scheduleCheck(player);
        }
    }
}
