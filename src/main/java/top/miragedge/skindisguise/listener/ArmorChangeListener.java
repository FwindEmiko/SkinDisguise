package top.miragedge.skindisguise.listener;

import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import top.miragedge.skindisguise.util.HelmetStateChecker;

/**
 * Paper 独有事件：玩家护甲栏发生变化（右键装备、快捷栏交换、/replaceitem 等）。
 * 注意：该事件不覆盖物品栏点击/拖拽等场景，其余场景由其他监听器兜底；
 * 统一交给 HelmetStateChecker 延迟判定。
 */
public final class ArmorChangeListener implements Listener {

    private final HelmetStateChecker checker;

    public ArmorChangeListener(HelmetStateChecker checker) {
        this.checker = checker;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onArmorChange(PlayerArmorChangeEvent event) {
        if (event.getSlotType() == PlayerArmorChangeEvent.SlotType.HEAD) {
            checker.scheduleCheck(event.getPlayer());
        }
    }
}
