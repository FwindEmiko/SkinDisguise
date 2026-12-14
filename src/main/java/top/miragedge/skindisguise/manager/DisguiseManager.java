package top.miragedge.skindisguise.manager;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.integration.SkinsRestorerIntegration;
import top.miragedge.skindisguise.skin.SkinData;
import top.miragedge.skindisguise.skin.SkinExtractor;
import top.miragedge.skindisguise.skin.SkinResolver;
import top.miragedge.skindisguise.util.GenerationGuard;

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
 * 恢复策略（全异步，主线程不做任何阻塞操作）：
 * 1. 摘下瞬间：主线程清状态、还原 Tab 名、把已知 profile 快照先贴回去（纯下发，无 IO）；
 * 2. 随后异步解析玩家真实皮肤（SR 皮肤库 → SR Mojang → HTTP）；
 * 3. 解析完成后回主线程，仅当「代号未变」且「玩家没有重新伪装」时才 setPlayerProfile。
 *    迟到结果一律丢弃，快速换戴不会被旧结果覆盖。
 *
 * 线程模型：所有公开方法在主线程调用（Bukkit API 要求）；内部把查询/解析全部
 * 丢给 {@link SkinResolver} 的异步线程，主线程只做非阻塞的 profile/Tab 下发。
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

    private final SkinDisguise plugin;

    private final Map<UUID, PlayerProfile> originalProfiles = new ConcurrentHashMap<>();
    private final Map<UUID, DisguiseContext> contexts = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastChangeMillis = new ConcurrentHashMap<>();
    /** 换戴/摘下代号：异步恢复结果只在代号未变时写回，防止迟到覆盖。 */
    private final GenerationGuard generation = new GenerationGuard();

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

        // 推进代号：任何还在路上的“恢复”结果都不允许覆盖这次新伪装
        generation.next(uuid);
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
        return removeDisguise(player, true);
    }

    /**
     * 摘下恢复（全异步）。
     *
     * <p>主线程只做三件非阻塞的事：清状态、还原 Tab 名、把已知 profile 快照先贴回去。
     * 玩家真实皮肤（SR 皮肤库 / Mojang）的查询全部在异步线程完成；回到主线程后只有
     * 代号仍是当前值、且玩家没有重新伪装时才写回，迟到的结果会被丢弃。</p>
     *
     * @param allowAsync false 用于插件禁用等场景（只做同步快照恢复，不发起异步查询）
     */
    public boolean removeDisguise(Player player, boolean allowAsync) {
        UUID uuid = player.getUniqueId();
        DisguiseContext context = contexts.remove(uuid);
        if (context == null) {
            return false;
        }
        long generation = this.generation.next(uuid);
        lastChangeMillis.remove(uuid);
        restoreListName(player, context.originalListName());

        // 主线程仅下发已知快照（非阻塞）；真正皮肤在异步解析完成后覆盖
        PlayerProfile snapshot = originalProfiles.get(uuid);
        if (snapshot != null) {
            player.setPlayerProfile(snapshot);
        }

        SkinResolver resolver = plugin.getSkinResolver();
        if (!allowAsync || !SkinsRestorerIntegration.isAvailable() || resolver == null) {
            originalProfiles.remove(uuid);
            return true;
        }

        String name = player.getName();
        SkinExtractor.HeadOwner owner = new SkinExtractor.HeadOwner(uuid, name);
        // 关闭远程查询时只查 SR 本地皮肤库（异步），不发起任何网络请求
        java.util.concurrent.CompletableFuture<SkinData> restore = plugin.isRemoteLookup()
                ? resolver.resolve(owner)
                : resolver.resolveStored(owner);
        restore.whenComplete((skin, throwable) -> {
            if (throwable != null || skin == null) {
                originalProfiles.remove(uuid);
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                Player online = plugin.getServer().getPlayer(uuid);
                if (online == null || !online.isOnline()) {
                    originalProfiles.remove(uuid);
                    return;
                }
                // 迟到结果：期间又换戴/摘下过，或已重新处于伪装状态 → 丢弃
                if (!DisguiseManager.this.generation.isCurrent(uuid, generation) || isDisguised(uuid)) {
                    return;
                }
                online.setPlayerProfile(buildRestoreProfile(online, skin));
                originalProfiles.remove(uuid);
            });
        });
        return true;
    }

    /** 恢复用 profile：UUID/名称保持玩家自身，只替换纹理（不改名）。 */
    private PlayerProfile buildRestoreProfile(Player player, SkinData skin) {
        PlayerProfile profile = player.getServer().createProfile(player.getUniqueId(), player.getName());
        profile.setProperty(new ProfileProperty("textures", skin.value(), skin.signature()));
        return profile;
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
        generation.clear(uuid);
    }

    /** 清除所有在线玩家的伪装（插件禁用时调用）。 */
    public void clearAllDisguises() {
        for (UUID uuid : new HashSet<>(contexts.keySet())) {
            Player player = plugin.getServer().getPlayer(uuid);
            if (player != null && player.isOnline()) {
                // 插件禁用：不发起异步查询，只做同步快照恢复
                removeDisguise(player, false);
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
