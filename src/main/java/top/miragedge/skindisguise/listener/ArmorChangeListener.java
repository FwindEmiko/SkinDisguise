package top.miragedge.skindisguise.listener;

import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.EquipmentSlot;
import top.miragedge.skindisguise.util.HelmetStateChecker;

/**
 * Paper 装备变更事件：玩家护甲栏发生变化（右键装备、快捷栏交换、
 * 发射器穿戴、耐久变化等）。
 *
 * 26.2 兼容说明：旧的 {@code com.destroystokyo.paper.event.player.PlayerArmorChangeEvent}
 * 自 1.21.4 起已被标记废弃（SlotType 不能准确表达槽位可接受物品），
 * Paper 官方建议改用 {@link EntityEquipmentChangedEvent}。这里只关心 HEAD 槽位，
 * 其余槽位变化直接忽略；事件不覆盖的物品栏点击/拖拽由 InventoryHelmetListener 兜底，
 * 统一交给 HelmetStateChecker 延迟判定。
 */
public final class ArmorChangeListener implements Listener {

    private final HelmetStateChecker checker;

    public ArmorChangeListener(HelmetStateChecker checker) {
        this.checker = checker;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEquipmentChanged(EntityEquipmentChangedEvent event) {
        if (!event.getEquipmentChanges().containsKey(EquipmentSlot.HEAD)) {
            return;
        }
        if (event.getEntity() instanceof Player player) {
            checker.scheduleCheck(player);
        }
    }
}
