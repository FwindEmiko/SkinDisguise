package top.miragedge.skindisguise.listener;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import top.miragedge.skindisguise.util.HelmetStateChecker;

/**
 * 会话级场景统一兜底：
 * - 加入：玩家重新登录时若头盔栏仍戴着头颅，重新应用伪装
 *   （setPlayerProfile 不跨会话，上次的伪装不会自动延续）；
 * - 死亡：keepInventory=false 时头颅随掉落离开头盔栏 → 按实际状态恢复；
 * - 重生：头盔保留则伪装延续，丢失则恢复。
 *
 * 全部交给 HelmetStateChecker 延迟 1 tick 判定，与其他事件路径共享去重。
 */
public final class SessionListener implements Listener {

    private final HelmetStateChecker checker;

    public SessionListener(HelmetStateChecker checker) {
        this.checker = checker;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        checker.scheduleCheck(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        checker.scheduleCheck(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRespawn(PlayerRespawnEvent event) {
        checker.scheduleCheck(event.getPlayer());
    }
}
