package top.miragedge.skindisguise.integration;

import net.skinsrestorer.api.SkinsRestorer;
import net.skinsrestorer.api.SkinsRestorerProvider;
import net.skinsrestorer.api.event.SkinApplyEvent;
import net.skinsrestorer.api.property.InputDataResult;
import net.skinsrestorer.api.property.MojangSkinDataResult;
import net.skinsrestorer.api.property.SkinProperty;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import top.miragedge.skindisguise.skin.SkinData;
import top.miragedge.skindisguise.skin.SkinExtractor.HeadOwner;
import top.miragedge.skindisguise.skin.TexturesCodec;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * SkinsRestorer 集成层（softdepend，SR 未安装时全部方法安全降级）。
 *
 * 解决离线服的三个问题：
 * 1. 离线玩家原始 profile 是 Steve/Alex，快照恢复会丢失 SR 皮肤
 *    → 摘下头颅时调用 SR API 重新应用玩家存储的皮肤；
 * 2. SR 可能在伪装期间刷新皮肤（换世界/传送/手动 /skin）
 *    → 订阅 SR 的 SkinApplyEvent，伪装中则下一 tick 重新断言伪装；
 * 3. 无纹理头颅补全：优先走 SR 自带的 Mojang 连接（有代理/重试配置）。
 *
 * 版本兼容：SR 14 及以下没有事件总线/部分 API，所有入口均捕获
 * Throwable（含 NoClassDefFoundError / NoSuchMethodError）安全降级。
 *
 * 线程模型：available 状态由主线程（onEnable/reload/插件启停事件）维护，
 * isAvailable() 只读 volatile，因此异步线程调用不会触碰 Bukkit API。
 */
public final class SkinsRestorerIntegration {

    private static volatile boolean available = false;
    private static volatile SkinsRestorer api = null;
    private static final Object LOCK = new Object();

    private SkinsRestorerIntegration() {
    }

    /** 在主线程重新探测 SR 可用性（onEnable / reload / SR 启停事件时调用）。 */
    public static void refreshAvailability() {
        synchronized (LOCK) {
            boolean detected = false;
            if (Bukkit.getPluginManager().isPluginEnabled("SkinsRestorer")) {
                try {
                    api = SkinsRestorerProvider.get();
                    detected = api != null;
                } catch (Throwable throwable) {
                    Bukkit.getLogger().log(Level.WARNING,
                            "[SkinDisguise] 检测到 SkinsRestorer 但 API 初始化失败（版本可能不兼容），将使用 profile 快照恢复。", throwable);
                    api = null;
                    detected = false;
                }
            } else {
                api = null;
            }
            available = detected;
        }
    }

    /** 读取当前 SR 可用状态（纯 volatile 读，异步线程安全）。 */
    public static boolean isAvailable() {
        return available;
    }

    /**
     * 让 SR 重新应用玩家存储的皮肤（摘下头颅恢复的正确路径）。
     *
     * @return true 表示 SR 已受理（未抛异常）。注意 SR 的 applySkin 是异步
     *         调度后立即返回，不代表皮肤已实际恢复；调用方应保留快照兜底。
     */
    public static boolean restoreSkin(Player player) {
        if (!isAvailable() || api == null || player == null) {
            return false;
        }
        try {
            api.getSkinApplier(Player.class).applySkin(player);
            return true;
        } catch (Throwable throwable) {
            Bukkit.getLogger().log(Level.WARNING,
                    "[SkinDisguise] SkinsRestorer 恢复皮肤失败: " + throwable.getMessage());
            return false;
        }
    }

    /**
     * 通过 SR 的 Mojang 连接查询皮肤纹理。
     * 优先按 UUID，其次按名称（SR 内部会处理名称 → UUID）。
     * 任何失败返回 null（调用方继续自有 HTTP 兜底）。
     */
    public static SkinData lookupSkin(HeadOwner owner) {
        if (!isAvailable() || api == null || owner == null) {
            return null;
        }
        try {
            if (owner.uuid() != null) {
                Optional<SkinProperty> property = api.getMojangAPI().getProfile(owner.uuid());
                if (property.isPresent()) {
                    return toSkinData(property.get(), owner);
                }
            }
            if (owner.name() != null && !owner.name().isBlank()) {
                Optional<MojangSkinDataResult> result = api.getMojangAPI().getSkin(owner.name());
                if (result.isPresent() && result.get().getSkinProperty() != null) {
                    return toSkinData(result.get().getSkinProperty(),
                            new HeadOwner(result.get().getUniqueId(), owner.name()));
                }
            }
        } catch (Throwable throwable) {
            Bukkit.getLogger().log(Level.FINE,
                    "[SkinDisguise] SkinsRestorer 纹理查询失败: " + throwable.getMessage());
        }
        return null;
    }

    /** 查询 SR 皮肤库中按名称/输入存储的皮肤（管理命令 disguise 离线目标用）。 */
    public static SkinData lookupStoredSkin(String playerName) {
        if (!isAvailable() || api == null || playerName == null) {
            return null;
        }
        try {
            Optional<InputDataResult> result = api.getSkinStorage().findSkinData(playerName);
            if (result.isPresent() && result.get().getProperty() != null) {
                return toSkinData(result.get().getProperty(), new HeadOwner(null, playerName));
            }
        } catch (Throwable throwable) {
            Bukkit.getLogger().log(Level.FINE,
                    "[SkinDisguise] SkinsRestorer 皮肤库查询失败: " + throwable.getMessage());
        }
        return null;
    }

    /**
     * 订阅 SR 皮肤应用事件。
     *
     * @param subscriber 订阅者（用于 SR 事件总线登记，一般传插件实例）
     * @param handler    事件处理器
     * @return false 表示事件总线不可用（SR 版本过低）
     */
    public static boolean subscribeSkinApply(Object subscriber, Consumer<SkinApplyEvent> handler) {
        if (!isAvailable() || api == null || subscriber == null || handler == null) {
            return false;
        }
        try {
            api.getEventBus().subscribe(subscriber, SkinApplyEvent.class, handler);
            return true;
        } catch (Throwable throwable) {
            Bukkit.getLogger().log(Level.WARNING,
                    "[SkinDisguise] SkinsRestorer 事件订阅失败（API 版本可能过低），皮肤自动刷新兼容已停用。");
            return false;
        }
    }

    private static SkinData toSkinData(SkinProperty property, HeadOwner owner) {
        if (property == null || property.getValue() == null || property.getValue().isBlank()) {
            return null;
        }
        String value = property.getValue();
        String ownerName = owner != null ? owner.name() : null;
        if (ownerName == null || ownerName.isBlank()) {
            ownerName = TexturesCodec.profileName(value);
        }
        UUID ownerUuid = owner != null ? owner.uuid() : null;
        if (ownerUuid == null) {
            ownerUuid = TexturesCodec.profileId(value);
        }
        SkinData.SkinModel model = TexturesCodec.isSlim(value) ? SkinData.SkinModel.SLIM : SkinData.SkinModel.CLASSIC;
        return new SkinData(ownerUuid, ownerName, value, property.getSignature(), model);
    }
}
