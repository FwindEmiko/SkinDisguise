package top.miragedge.skindisguise.skin;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * 从头颅物品 / PlayerProfile 中提取皮肤纹理。
 */
public final class SkinExtractor {

    /**
     * 头颅的主人标识。uuid 与 name 至少其一非空。
     */
    public record HeadOwner(UUID uuid, String name) {

        /** 稳定指纹，用于缓存键与去重。 */
        public String fingerprint() {
            if (uuid != null) {
                return "u:" + uuid;
            }
            if (name != null && !name.isBlank()) {
                return "n:" + name.toLowerCase(Locale.ROOT);
            }
            return "none";
        }
    }

    /**
     * 未解析的纹理原始数据：只含字符串，不触发任何解码。
     * 由主线程从物品/Profile 读出，再交给异步线程 {@link #decode(RawTextures)}。
     */
    public record RawTextures(String value, String signature, UUID ownerUuid, String ownerName) {

        /** 去重指纹（同一串纹理视为同一外观）。 */
        public String fingerprint() {
            return "t:" + Integer.toHexString(value == null ? 0 : value.hashCode());
        }
    }

    private SkinExtractor() {
    }

    public static boolean isPlayerHead(ItemStack item) {
        return item != null && item.getType() == Material.PLAYER_HEAD;
    }

    /** 读取头颅的主人信息；不是玩家头颅或没有任何主人信息时返回 null。 */
    public static HeadOwner headOwner(ItemStack item) {
        if (!isPlayerHead(item)) {
            return null;
        }
        if (!(item.getItemMeta() instanceof SkullMeta meta)) {
            return null;
        }
        PlayerProfile profile = meta.getPlayerProfile();
        if (profile == null) {
            // 部分插件/NMS 生成的头颅只设置了 OwningPlayer
            org.bukkit.OfflinePlayer owning = meta.getOwningPlayer();
            if (owning == null) {
                return null;
            }
            UUID uuid = owning.getUniqueId();
            String name = owning.getName();
            if (uuid == null && (name == null || name.isBlank())) {
                return null;
            }
            return new HeadOwner(uuid, name);
        }
        UUID uuid = profile.getId();
        String name = profile.getName();
        if (uuid == null && (name == null || name.isBlank())) {
            return null;
        }
        return new HeadOwner(uuid, name);
    }

    /** 从头颅物品读取原始纹理（主线程安全，不做解码）。 */
    public static Optional<RawTextures> rawTextures(ItemStack item) {
        if (!isPlayerHead(item)) {
            return Optional.empty();
        }
        if (!(item.getItemMeta() instanceof SkullMeta meta)) {
            return Optional.empty();
        }
        return rawTextures(meta.getPlayerProfile());
    }

    /** 从任意 PlayerProfile 读取原始纹理（主线程安全，不做解码）。 */
    public static Optional<RawTextures> rawTextures(PlayerProfile profile) {
        if (profile == null || profile.getProperties() == null) {
            return Optional.empty();
        }
        ProfileProperty textures = null;
        for (ProfileProperty property : profile.getProperties()) {
            if ("textures".equals(property.getName())) {
                textures = property;
                break;
            }
        }
        if (textures == null || textures.getValue() == null || textures.getValue().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new RawTextures(textures.getValue(), textures.getSignature(),
                profile.getId(), profile.getName()));
    }

    /**
     * 解析原始纹理为 {@link SkinData}（base64 + JSON，纯 CPU）。
     * 只允许在异步线程调用。
     */
    public static SkinData decode(RawTextures raw) {
        if (raw == null || raw.value() == null || raw.value().isBlank()) {
            throw new IllegalArgumentException("纹理数据为空");
        }
        String value = raw.value();
        String ownerName = raw.ownerName();
        if (ownerName == null || ownerName.isBlank()) {
            ownerName = TexturesCodec.profileName(value);
        }
        UUID ownerUuid = raw.ownerUuid();
        if (ownerUuid == null) {
            ownerUuid = TexturesCodec.profileId(value);
        }
        SkinData.SkinModel model = TexturesCodec.isSlim(value)
                ? SkinData.SkinModel.SLIM : SkinData.SkinModel.CLASSIC;
        return new SkinData(ownerUuid, ownerName, value, raw.signature(), model);
    }

    /** 兼容入口：读取并立即解析。会做 CPU 解码，只应在异步线程或单元测试中调用。 */
    public static Optional<SkinData> extractTextures(ItemStack item) {
        return rawTextures(item).map(SkinExtractor::decode);
    }

    /** 兼容入口：读取并立即解析。会做 CPU 解码，只应在异步线程或单元测试中调用。 */
    public static Optional<SkinData> extractTextures(PlayerProfile profile) {
        return rawTextures(profile).map(SkinExtractor::decode);
    }
}
