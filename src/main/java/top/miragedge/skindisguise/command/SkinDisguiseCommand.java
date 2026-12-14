package top.miragedge.skindisguise.command;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.integration.FloodgateIntegration;
import top.miragedge.skindisguise.manager.DisguiseManager;
import top.miragedge.skindisguise.skin.SkinData;
import top.miragedge.skindisguise.skin.SkinExtractor;
import top.miragedge.skindisguise.skin.SkinExtractor.HeadOwner;
import top.miragedge.skindisguise.skin.SkinExtractor.RawTextures;
import top.miragedge.skindisguise.skin.SkinResolver;
import top.miragedge.skindisguise.util.Messages;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * 管理命令：
 *
 * /skindisguise reload                重载配置
 * /skindisguise status [player]       查看伪装状态
 * /skindisguise clear [player]        清除指定玩家的伪装（仅摘下真正触发伪装的头颅）
 * /skindisguise disguise <player> <target>  手动伪装（管理员调试用）
 *
 * 权限：skindisguise.admin（默认 op）
 */
public final class SkinDisguiseCommand implements TabExecutor {

    private static final List<String> SUB_COMMANDS = List.of("reload", "status", "clear", "disguise");

    private final SkinDisguise plugin;
    private final SkinResolver skinResolver;

    public SkinDisguiseCommand(SkinDisguise plugin, SkinResolver skinResolver) {
        this.plugin = plugin;
        this.skinResolver = skinResolver;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("skindisguise.admin")) {
            Messages.send(sender, plugin, "no-permission");
            return true;
        }
        if (args.length == 0) {
            usage(sender);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> {
                plugin.reloadPlugin();
                Messages.send(sender, plugin, "reload-success");
            }
            case "status" -> handleStatus(sender, args);
            case "clear" -> handleClear(sender, args);
            case "disguise" -> handleDisguise(sender, args);
            default -> usage(sender);
        }
        return true;
    }

    private void handleStatus(CommandSender sender, String[] args) {
        Player target;
        if (args.length >= 2) {
            target = FloodgateIntegration.resolvePlayer(args[1]);
            if (target == null) {
                Messages.send(sender, plugin, "player-not-found", Map.of("player", args[1]));
                return;
            }
        } else if (sender instanceof Player player) {
            target = player;
        } else {
            Messages.send(sender, plugin, "players-only");
            return;
        }

        DisguiseManager manager = plugin.getDisguiseManager();
        if (manager.isDisguised(target.getUniqueId())) {
            String targetName = manager.getDisguisedTargetName(target.getUniqueId());
            Messages.send(sender, plugin, "status-disguised",
                    Map.of("player", target.getName(), "target", targetName == null ? "未知" : targetName));
        } else {
            Messages.send(sender, plugin, "status-normal", Map.of("player", target.getName()));
        }
    }

    private void handleClear(CommandSender sender, String[] args) {
        Player target = resolveTargetPlayer(sender, args, 1);
        if (target == null) {
            return;
        }
        DisguiseManager manager = plugin.getDisguiseManager();
        DisguiseManager.DisguiseContext context = manager.getContext(target.getUniqueId());
        if (context == null) {
            Messages.send(sender, plugin, "clear-not-disguised", Map.of("player", target.getName()));
            return;
        }

        // 仅当头盔栏头颅确为“触发当前伪装的那颗”时才取下归还，避免误操作无关头颅
        ItemStack helmet = target.getInventory().getHelmet();
        if (SkinExtractor.isPlayerHead(helmet)) {
            // 只比较原始纹理字符串，不在主线程做 base64/JSON 解码
            Optional<RawTextures> helmetSkin = SkinExtractor.rawTextures(helmet);
            boolean isTriggerHead = helmetSkin
                    .map(raw -> raw.value().equals(context.skin().value()))
                    .orElse(false);
            if (isTriggerHead) {
                target.getInventory().setHelmet(null);
                for (ItemStack leftover : target.getInventory().addItem(helmet).values()) {
                    target.getWorld().dropItemNaturally(target.getLocation(), leftover);
                }
                Messages.send(target, plugin, "head-unequipped");
            }
        }

        manager.removeDisguise(target);
        Messages.send(target, plugin, "disguise-removed");
        Messages.send(sender, plugin, "clear-success", Map.of("player", target.getName()));
    }

    private void handleDisguise(CommandSender sender, String[] args) {
        if (args.length < 3) {
            usage(sender);
            return;
        }
        String targetName = args[1] == null ? "" : args[1].trim();
        String skinTargetRaw = args[2] == null ? "" : args[2].trim();
        if (targetName.isEmpty() || skinTargetRaw.isEmpty()) {
            usage(sender);
            return;
        }
        Player target = FloodgateIntegration.resolvePlayer(targetName);
        if (target == null) {
            Messages.send(sender, plugin, "player-not-found", Map.of("player", targetName));
            return;
        }

        // 目标在线 → 主线程只读原始纹理字符串，解码/查询全部交给异步线程
        Player skinPlayer = FloodgateIntegration.resolvePlayer(skinTargetRaw);
        if (skinPlayer != null) {
            Optional<RawTextures> raw = SkinExtractor.rawTextures(skinPlayer.getPlayerProfile());
            if (raw.isPresent()) {
                resolveRawAsync(sender, target, raw.get(), skinTargetRaw);
                return;
            }
            resolveAsync(sender, target,
                    new HeadOwner(skinPlayer.getUniqueId(), skinPlayer.getName()), skinTargetRaw);
            return;
        }

        // 目标离线 → 解析链内部会先查 SR 皮肤库（异步），主线程不做任何查库
        resolveAsync(sender, target, new HeadOwner(null, skinTargetRaw), skinTargetRaw);
    }

    private void resolveAsync(CommandSender sender, Player target, HeadOwner owner, String displayTarget) {
        Messages.send(sender, plugin, "lookup-pending", Map.of("target", displayTarget));
        handleResolved(sender, target, displayTarget, skinResolver.resolve(owner));
    }

    /** 已拿到原始纹理：解码走异步线程，主线程只负责最后的 profile 下发。 */
    private void resolveRawAsync(CommandSender sender, Player target, RawTextures raw, String displayTarget) {
        Messages.send(sender, plugin, "lookup-pending", Map.of("target", displayTarget));
        handleResolved(sender, target, displayTarget, skinResolver.resolve(raw));
    }

    private void handleResolved(CommandSender sender, Player target, String displayTarget,
                                CompletableFuture<SkinData> future) {
        future.whenComplete((skin, throwable) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                // sender 可能已下线：控制台始终有效，Player 下线则不再向它发消息
                CommandSender effectiveSender = (sender instanceof Player p && !p.isOnline()) ? null : sender;
                if (!target.isOnline()) {
                    if (effectiveSender != null) {
                        Messages.send(effectiveSender, plugin, "target-not-found", Map.of("target", displayTarget));
                    }
                    return;
                }
                if (throwable != null || skin == null) {
                    if (effectiveSender != null) {
                        Messages.send(effectiveSender, plugin, "target-not-found", Map.of("target", displayTarget));
                    }
                    return;
                }
                applyAndNotify(effectiveSender, target, skin);
            });
        });
    }

    private void applyAndNotify(CommandSender sender, Player target, SkinData skin) {
        DisguiseManager.ApplyResult result = plugin.getDisguiseManager().applyCommandDisguise(target, skin);
        if (result == DisguiseManager.ApplyResult.COOLDOWN) {
            Messages.send(sender, plugin, "cooldown-active");
            return;
        }
        Messages.send(sender, plugin, "disguise-success",
                Map.of("player", target.getName(), "target", skin.displayName()));
        Messages.send(target, plugin, "disguise-notify", Map.of("target", skin.displayName()));
    }

    /** 解析目标玩家：指定名称 / 缺省为发送者本人（非玩家发送者缺省时报错）。 */
    private Player resolveTargetPlayer(CommandSender sender, String[] args, int index) {
        if (args.length > index) {
            Player target = FloodgateIntegration.resolvePlayer(args[index]);
            if (target == null) {
                Messages.send(sender, plugin, "player-not-found", Map.of("player", args[index]));
            }
            return target;
        }
        if (sender instanceof Player player) {
            return player;
        }
        Messages.send(sender, plugin, "players-only");
        return null;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("skindisguise.admin")) {
            return Collections.emptyList();
        }
        if (args.length == 1) {
            return filter(SUB_COMMANDS, args[0]);
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status", "clear" -> {
                if (args.length == 2) {
                    return filter(onlinePlayerNames(), args[1]);
                }
            }
            case "disguise" -> {
                if (args.length == 2) {
                    return filter(onlinePlayerNames(), args[1]);
                }
                if (args.length == 3) {
                    return filter(onlinePlayerNames(), args[2]);
                }
            }
            default -> {
            }
        }
        return Collections.emptyList();
    }

    private void usage(CommandSender sender) {
        Messages.send(sender, plugin, "unknown-command", Map.of("usage", usageText()));
    }

    private String usageText() {
        return "/skindisguise <reload|status|clear|disguise>";
    }

    private static List<String> filter(List<String> candidates, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(candidate);
            }
        }
        return result;
    }

    private static List<String> onlinePlayerNames() {
        List<String> names = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            names.add(player.getName());
        }
        return names;
    }
}
