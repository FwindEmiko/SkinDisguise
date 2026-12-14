package top.miragedge.skindisguise.util;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.manager.DisguiseManager;
import top.miragedge.skindisguise.skin.SkinData;
import top.miragedge.skindisguise.skin.SkinExtractor;
import top.miragedge.skindisguise.skin.SkinExtractor.HeadOwner;
import top.miragedge.skindisguise.skin.SkinExtractor.RawTextures;
import top.miragedge.skindisguise.skin.SkinResolver;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 头盔栏状态统一判定器。
 *
 * 设计要点：
 * - 所有可能改变头盔栏的事件只调用 scheduleCheck()，延迟 1 tick 后
 *   读取头盔栏「实际状态」再做判定 —— 不信任单个事件参数，天然覆盖
 *   右键装备、快捷栏交换、拖放、shift 移动、发射器、耐久耗尽、死亡
 *   掉落、重生、重新登录等全部场景，且同 tick 内多次触发自动合并；
 * - 头颅自带纹理 → 直接应用；无纹理 → 异步解析（带缓存），完成后
 *   校验头盔仍是同一头颅再应用，防止异步竞态；
 * - 无纹理且解析失败/禁用查询时，若头盔已从旧伪装头颅切换，会先清除
 *   旧自动伪装，避免「头盔与皮肤不一致」；并对同一头颅只提示一次；
 * - 命令伪装（pinned）不受头盔栏状态影响，直到被 clear / 退出清除；
 *   戴上头颅后则被头颅接管（转为自动伪装）。
 */
public final class HelmetStateChecker {

    private final SkinDisguise plugin;
    private final SkinResolver skinResolver;

    /** 已排队待检查的玩家（同 tick 去重）。 */
    private final Set<UUID> scheduled = ConcurrentHashMap.newKeySet();
    /** 每个玩家最后一次提示"无纹理/查询失败"的头颅指纹（防刷屏）。 */
    private final Map<UUID, String> lastFailedFingerprint = new ConcurrentHashMap<>();

    public HelmetStateChecker(SkinDisguise plugin, SkinResolver skinResolver) {
        this.plugin = plugin;
        this.skinResolver = skinResolver;
    }

    /** 事件驱动入口：下一 tick 检查头盔栏实际状态。 */
    public void scheduleCheck(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!scheduled.add(player.getUniqueId())) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            scheduled.remove(player.getUniqueId());
            if (player.isOnline()) {
                checkNow(player);
            }
        });
    }

    /** 立即检查头盔栏并同步伪装状态（主线程调用）。 */
    public void checkNow(Player player) {
        UUID uuid = player.getUniqueId();
        DisguiseManager manager = plugin.getDisguiseManager();
        ItemStack helmet = player.getInventory().getHelmet();
        HeadOwner owner = SkinExtractor.headOwner(helmet);

        if (owner == null) {
            // 头盔栏不是玩家头颅：自动伪装恢复原状；命令伪装（pinned）保持
            lastFailedFingerprint.remove(uuid);
            if (manager.isDisguised(uuid) && !manager.isPinned(uuid)) {
                manager.removeDisguise(player);
                Messages.send(player, plugin, "disguise-removed");
            }
            return;
        }

        // 无权限不触发自动伪装（保持现状，避免误恢复管理员的命令伪装）
        if (!player.hasPermission("skindisguise.use")) {
            return;
        }

        // 主线程只读原始纹理字符串；base64/JSON 解码放到异步线程，避免主线程做 CPU 解析
        Optional<RawTextures> direct = SkinExtractor.rawTextures(helmet);
        if (direct.isPresent()) {
            lastFailedFingerprint.remove(uuid);
            applyWhenReady(player, owner, skinResolver.resolve(direct.get()), "lookup-failed");
            return;
        }

        // 无纹理：若当前头盔已与旧自动伪装头颅不同，先清除旧伪装，避免状态错位
        clearStaleAutoDisguise(player, manager, owner);

        if (!plugin.isRemoteLookup()) {
            notifyFailure(player, owner, "no-texture");
            return;
        }

        // 在线玩家 profile 的原始纹理在主线程读取（字符串拷贝），再交给异步解码/查询
        applyWhenReady(player, owner, skinResolver.resolve(owner, onlineHint(owner)), "lookup-failed");
    }

    /**
     * 异步结果回到主线程后再应用：期间头盔被换掉则按当前实际状态重新判定，
     * 绝不把过期的查询结果写回去。
     */
    private void applyWhenReady(Player player, HeadOwner owner, CompletableFuture<SkinData> future,
                                String failureKey) {
        future.whenComplete((skin, throwable) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) {
                    return;
                }
                if (throwable != null || skin == null) {
                    notifyFailure(player, owner, failureKey);
                    return;
                }
                HeadOwner current = SkinExtractor.headOwner(player.getInventory().getHelmet());
                if (current == null || !sameOwner(current, owner)) {
                    // 头盔在异步查询期间被换掉 → 按当前实际状态重新判定
                    scheduleCheck(player);
                    return;
                }
                lastFailedFingerprint.remove(player.getUniqueId());
                applyResolved(player, skin);
            });
        });
    }

    /**
     * 主线程读取在线玩家 profile 的原始纹理（只做字符串拷贝，不解码），
     * 作为免网络快路径；玩家不在线时返回 null。
     */
    private RawTextures onlineHint(HeadOwner owner) {
        if (owner == null || owner.uuid() == null) {
            return null;
        }
        Player online = plugin.getServer().getPlayer(owner.uuid());
        if (online == null || !online.isOnline()) {
            return null;
        }
        return SkinExtractor.rawTextures(online.getPlayerProfile()).orElse(null);
    }

    /** 清除与当前头盔 owner 不一致的旧自动伪装（pinned 不受影响）。 */
    private void clearStaleAutoDisguise(Player player, DisguiseManager manager, HeadOwner owner) {
        UUID uuid = player.getUniqueId();
        if (!manager.isDisguised(uuid) || manager.isPinned(uuid)) {
            return;
        }
        DisguiseManager.DisguiseContext context = manager.getContext(uuid);
        if (context == null) {
            return;
        }
        if (sameOwnerAsContext(owner, context)) {
            return;
        }
        manager.removeDisguise(player);
        Messages.send(player, plugin, "disguise-removed");
    }

    private void applyResolved(Player player, SkinData skin) {
        DisguiseManager.ApplyResult result = plugin.getDisguiseManager().applyDisguise(player, skin);
        switch (result) {
            case APPLIED -> Messages.send(player, plugin, "disguise-applied");
            case COOLDOWN -> {
                // 冷却结束后按头盔当前实际状态再判定一次（期间可能又换了头盔）
                long remainingMs = plugin.getDisguiseManager().getCooldownRemainingMillis(player.getUniqueId());
                long delayTicks = Math.max(1, remainingMs / 50 + 1);
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                    if (player.isOnline()) {
                        checkNow(player);
                    }
                }, delayTicks);
            }
            case UNCHANGED -> {
                // 已是同一伪装，无需操作（applyDisguise 内部已做外部覆盖重新断言）
            }
        }
    }

    /** 无纹理/查询失败提示：同一头颅只提示一次。 */
    private void notifyFailure(Player player, HeadOwner owner, String messageKey) {
        String fingerprint = owner.fingerprint();
        String previous = lastFailedFingerprint.put(player.getUniqueId(), fingerprint);
        if (!fingerprint.equals(previous)) {
            Messages.send(player, plugin, messageKey);
        }
    }

    /** 玩家退出时清理该玩家的检查状态。 */
    public void handleQuit(UUID uuid) {
        scheduled.remove(uuid);
        lastFailedFingerprint.remove(uuid);
    }

    private static boolean sameOwner(HeadOwner a, HeadOwner b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.uuid() != null && b.uuid() != null) {
            return a.uuid().equals(b.uuid());
        }
        if (a.name() != null && b.name() != null) {
            return a.name().equalsIgnoreCase(b.name());
        }
        return false;
    }

    private static boolean sameOwnerAsContext(HeadOwner owner, DisguiseManager.DisguiseContext context) {
        if (owner == null || context == null) {
            return false;
        }
        SkinData skin = context.skin();
        if (owner.uuid() != null && skin.ownerUuid() != null) {
            return owner.uuid().equals(skin.ownerUuid());
        }
        if (owner.name() != null && skin.ownerName() != null) {
            return owner.name().equalsIgnoreCase(skin.ownerName());
        }
        return false;
    }
}
