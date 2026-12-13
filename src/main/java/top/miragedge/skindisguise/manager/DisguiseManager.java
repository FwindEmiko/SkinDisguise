package top.miragedge.skindisguise.manager;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.integration.SkinsRestorerIntegration;
import top.miragedge.skindisguise.skin.SkinData;

import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 伪装管理器（核心状态机）。
 *
 * 状态：
 * - originalProfiles: 玩家 UUID → 首次伪装前的 PlayerProfile 快照（恢复兜底）
 * - contexts:         玩家 UUID → 当前伪装上下文（纹理数据 + 是否命令固定 + 原始 Tab 名）
 * - lastChangeMillis: 玩家 UUID → 最近一次换皮时间戳（冷却用）
 *
 * 两种伪装来源：
 * - 自动（头盔）：头盔摘除/掉落/损坏时由 HelmetStateChecker 恢复；
 * - 命令（pinned）：管理员通过 /skindisguise disguise 施加，无视头盔栏
 *   状态持续到 /skindisguise clear、玩家退出或插件禁用（重新戴上头颅时
 *   仍会被头颅接管，转为自动伪装）。
 *
 * 恢复策略（按优先级）：
 * 1. SkinsRestorer 在线 → 调用 SR API 重新应用玩家存储的皮肤。
 *    SR 的 applySkin 是异步“受理”，因此快照会保留到确认 SR 生效（延迟校验
 *    profile 已离开伪装纹理）后才删除，SR 失败时仍可用快照兜底。
 * 2. SR 不可用/失败 → 用保存的原始 profile 快照恢复。
 *
 * 线程模型：所有公开方法必须在主线程调用（Bukkit API 要求）。
 * 内部集合使用 ConcurrentHashMap 仅为防御性并发，不改变调用约束。
 */
public final class DisguiseManager {

    /** applyDisguise 的结果：已应用 / 未变化（同一纹理）/ 冷却中。 */
    public enum ApplyResult {
        APPLIED,
        UNCHANGED,
        COOLDOWN
    }

    /** 单个玩家的伪装上下文。 */
    public record DisguiseContext(SkinData skin, boolean pinned, Component originalListName) {
    }

    /** 合法显示名的最大长度（Minecraft 玩家名上限）。 */
    private static final int MAX_NAME_LENGTH = 16;

    /** SR 异步恢复的确认延迟（tick）；太短可能 SR 尚未生效。 */
    private static final long SR_RESTORE_VERIFY_DELAY_TICKS = 20L;

    private final SkinDisguise plugin;

    private final Map<UUID, PlayerProfile> originalProfiles = new ConcurrentHashMap<>();
    private final Map<UUID, DisguiseContext> contexts = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastChangeMillis = new ConcurrentHashMap<>();

    public DisguiseManager(SkinDisguise plugin) {
        this.plugin = plugin;
    }

    /**
     * 应用自动伪装（头盔触发）。
     *
     * @return APPLIED 已生效；UNCHANGED 与当前伪装相同（去重）；COOLDOWN 冷却中未执行
     */
    public ApplyResult applyDisguise(Player player, SkinData skin) {
        return applyInternal(player, skin, false);
    }

    /**
     * 应用命令伪装（管理员 /skindisguise disguise，固定到被清除为止）。
     */
    public ApplyResult applyCommandDisguise(Player player, SkinData skin) {
        return applyInternal(player, skin, true);
    }

    private ApplyResult applyInternal(Player player, SkinData skin, boolean pinned) {
        UUID uuid = player.getUniqueId();

        long now = System.currentTimeMillis();
        Long last = lastChangeMillis.get(uuid);
        long cooldownMs = plugin.getCooldownTicks() * 50L;
        if (last != null && cooldownMs > 0 && now - last < cooldownMs) {
            return ApplyResult.COOLDOWN;
        }

        DisguiseContext current = contexts.get(uuid);
        if (current != null && current.skin().value().equals(skin.value())) {
            // 纹理未变：命令伪装可把自动伪装升级为固定；若 profile 已被外部覆盖则重新断言
            if (pinned && !current.pinned()) {
                contexts.put(uuid, new DisguiseContext(current.skin(), true, current.originalListName()));
            }
            reapplyDisguise(player);
            return ApplyResult.UNCHANGED;
        }

        // 首次伪装时保存原始 profile 快照（fallback 用）与原始 Tab 显示名
        originalProfiles.putIfAbsent(uuid, player.getPlayerProfile());
        Component originalListName = player.playerListName();

        player.setPlayerProfile(buildProfile(player, skin));
        contexts.put(uuid, new DisguiseContext(skin, pinned, originalListName));
        lastChangeMillis.put(uuid, now);
        syncTabList(player, originalListName);
        return ApplyResult.APPLIED;
    }

    /**
     * 重新断言当前伪装（SkinsRestorer 等外部插件覆盖了 profile 时调用）。
     * 静默执行：不保存新快照、不发消息、不更新冷却。
     */
    public void reapplyDisguise(Player player) {
        UUID uuid = player.getUniqueId();
        DisguiseContext context = contexts.get(uuid);
        if (context == null || !player.isOnline()) {
            return;
        }
        if (profileMatches(player, context.skin().value())) {
            return;
        }
        player.setPlayerProfile(buildProfile(player, context.skin()));
        syncTabList(player, context.originalListName());
    }

    /**
     * 恢复玩家原始皮肤（自动与命令伪装通用）。
     *
     * @return true 表示此前确实处于伪装状态（本次执行了恢复）
     */
    public boolean removeDisguise(Player player) {
        UUID uuid = player.getUniqueId();
        DisguiseContext context = contexts.remove(uuid);
        PlayerProfile fallback = originalProfiles.get(uuid);
        lastChangeMillis.remove(uuid);
        if (context == null) {
            return false;
        }

        boolean restored = false;
        if (SkinsRestorerIntegration.isAvailable()) {
            try {
                restored = SkinsRestorerIntegration.restoreSkin(player);
            } catch (Throwable throwable) {
                plugin.getLogger().warning(
                        "通过 SkinsRestorer 恢复 " + player.getName() + " 的皮肤时发生异常，回退到 profile 快照。");
            }
        }

        if (restored) {
            // SR 是异步“受理”：保留快照到确认生效；确认失败或玩家已重新伪装则放弃恢复动作
            scheduleSkinsRestorerRestoreVerification(uuid, context);
        } else {
            originalProfiles.remove(uuid);
            if (fallback != null) {
                player.setPlayerProfile(fallback);
                restored = true;
            }
        }

        restoreListName(player, context.originalListName());

        if (!restored) {
            plugin.getLogger().warning(
                    "未能恢复 " + player.getName() + " 的原始皮肤（SkinsRestorer 不可用且没有 profile 快照）。");
        }
        return true;
    }

    private void scheduleSkinsRestorerRestoreVerification(UUID uuid, DisguiseContext context) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            Player player = plugin.getServer().getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                originalProfiles.remove(uuid);
                return;
            }
            // 已重新伪装：保留原快照作为新的兜底，不覆盖当前伪装
            if (isDisguised(uuid)) {
                return;
            }
            PlayerProfile snapshot = originalProfiles.remove(uuid);
            if (snapshot == null) {
                return;
            }
            // 若 SR 已生效，profile 应已离开伪装纹理；仍在伪装纹理内则用快照兜底
            if (profileMatches(player, context.skin().value())) {
                player.setPlayerProfile(snapshot);
            }
        }, SR_RESTORE_VERIFY_DELAY_TICKS);
    }

    private void restoreListName(Player player, Component originalListName) {
        if (plugin.isChangeDisplayName()) {
            player.playerListName(originalListName);
        }
    }

    public boolean isDisguised(UUID uuid) {
        return contexts.containsKey(uuid);
    }

    /** 是否处于命令固定伪装（头盔摘除也不会自动恢复）。 */
    public boolean isPinned(UUID uuid) {
        DisguiseContext context = contexts.get(uuid);
        return context != null && context.pinned();
    }

    public DisguiseContext getContext(UUID uuid) {
        return contexts.get(uuid);
    }

    /** 当前伪装目标的展示名（status 命令用）；未伪装返回 null。 */
    public String getDisguisedTargetName(UUID uuid) {
        DisguiseContext context = contexts.get(uuid);
        return context == null ? null : context.skin().displayName();
    }

    /** 距离冷却解除还剩余的毫秒数（无冷却/未换过皮返回 0）。 */
    public long getCooldownRemainingMillis(UUID uuid) {
        Long last = lastChangeMillis.get(uuid);
        long cooldownMs = plugin.getCooldownTicks() * 50L;
        if (last == null || cooldownMs <= 0) {
            return 0;
        }
        return Math.max(0, cooldownMs - (System.currentTimeMillis() - last));
    }

    /** 玩家退出：清空其全部伪装状态（setPlayerProfile 不跨会话，无需恢复）。 */
    public void handleQuit(UUID uuid) {
        originalProfiles.remove(uuid);
        contexts.remove(uuid);
        lastChangeMillis.remove(uuid);
    }

    /** 清除所有在线玩家的伪装（插件禁用时调用）。 */
    public void clearAllDisguises() {
        for (UUID uuid : new HashSet<>(contexts.keySet())) {
            Player player = plugin.getServer().getPlayer(uuid);
            if (player != null && player.isOnline()) {
                removeDisguise(player);
            }
        }
        originalProfiles.clear();
        contexts.clear();
        lastChangeMillis.clear();
    }

    /** 构造伪装 profile：UUID 保持玩家自身，名称按配置，纹理替换为目标皮肤。 */
    private PlayerProfile buildProfile(Player player, SkinData skin) {
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        if (plugin.isChangeDisplayName() && isValidDisplayName(skin.ownerName())
                && !skin.ownerName().equalsIgnoreCase(player.getName())) {
            name = skin.ownerName();
        }
        PlayerProfile profile = player.getServer().createProfile(uuid, name);
        profile.setProperty(new ProfileProperty("textures", skin.value(), skin.signature()));
        return profile;
    }

    /**
     * 头颅主人名称只有在符合玩家名约束时才作为显示名使用，
     * 防止来源不明的头颅把非法名称写进 profile。
     */
    private static boolean isValidDisplayName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_NAME_LENGTH || trimmed.length() != name.length()) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || c == '§') {
                return false;
            }
        }
        return true;
    }

    /**
     * Tab 列表同步：
     * - 仅当 change-display-name=true 时接管 Tab 名，避免破坏其他昵称插件；
     * - update-tab-list=true  → 清除自定义名称，跟随 profile 名（伪装名）
     * - update-tab-list=false → 固定为玩家原名
     */
    private void syncTabList(Player player, Component originalListName) {
        if (!plugin.isChangeDisplayName()) {
            return;
        }
        if (!plugin.isUpdateTabList()) {
            player.playerListName(Component.text(player.getName()));
        } else {
            // 跟随 profile 名（伪装名）；真正恢复由 removeDisguise 还原 originalListName
            player.playerListName(null);
        }
    }

    /** 检查玩家当前 profile 的 textures 是否已等于目标纹理（避免重复 setPlayerProfile）。 */
    private boolean profileMatches(Player player, String textureValue) {
        PlayerProfile profile = player.getPlayerProfile();
        if (profile == null || profile.getProperties() == null) {
            return false;
        }
        for (ProfileProperty property : profile.getProperties()) {
            if ("textures".equals(property.getName()) && textureValue.equals(property.getValue())) {
                return true;
            }
        }
        return false;
    }
}
