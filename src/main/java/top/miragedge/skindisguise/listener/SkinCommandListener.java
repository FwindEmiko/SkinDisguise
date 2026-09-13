package top.miragedge.skindisguise.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.util.Messages;

import java.util.Locale;
import java.util.Set;

/**
 * 伪装期间禁止皮肤类命令（/skin /sr /skinsrestorer /setskin 等，可配置）。
 *
 * 仅剥离已知皮肤命令所属的命令空间（minecraft/sr/skinsrestorer/skins），
 * 避免把其他插件的 `xxx:skin` 误拦。
 *
 * 与 SkinsRestorer 的联动：即便命令绕过本拦截（例如代理端 / 其他插件
 * 直接调用 API），SR 的 SkinApplyEvent 监听也会在下一 tick 重新断言伪装，
 * 两道防线保证伪装状态不被意外破坏。
 */
public final class SkinCommandListener implements Listener {

    private static final Set<String> KNOWN_SKIN_NAMESPACES = Set.of("minecraft", "sr", "skinsrestorer", "skins");

    private final SkinDisguise plugin;

    public SkinCommandListener(SkinDisguise plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!plugin.isBlockSkinCommands()) {
            return;
        }
        Player player = event.getPlayer();
        if (!plugin.getDisguiseManager().isDisguised(player.getUniqueId())) {
            return;
        }
        if (player.hasPermission("skindisguise.bypass")) {
            return;
        }

        String message = event.getMessage();
        if (message == null || message.isBlank() || message.charAt(0) != '/') {
            return;
        }

        // 提取命令名（不含斜杠、不含参数）
        String command = message.substring(1).trim().split("\s+")[0].toLowerCase(Locale.ROOT);
        int colon = command.indexOf(':');
        if (colon >= 0) {
            String namespace = command.substring(0, colon);
            String stripped = command.substring(colon + 1);
            // 只剥离已知皮肤命令命名空间，避免误拦截其他插件命令
            if (KNOWN_SKIN_NAMESPACES.contains(namespace)) {
                command = stripped;
            }
        }
        if (command.isEmpty()) {
            return;
        }

        Set<String> blocked = plugin.getSkinCommandAliases();
        if (blocked.contains(command)) {
            event.setCancelled(true);
            Messages.send(player, plugin, "skin-command-blocked");
        }
    }
}
