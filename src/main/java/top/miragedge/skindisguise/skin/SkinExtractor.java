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

    /** 从头颅物品直接提取纹理（头颅自带 textures property 时可用）。 */
    public static Optional<SkinData> extractTextures(ItemStack item) {
        if (!isPlayerHead(item)) {
            return Optional.empty();
        }
        if (!(item.getItemMeta() instanceof SkullMeta meta)) {
            return Optional.empty();
        }
        return extractTextures(meta.getPlayerProfile());
    }

    /** 从任意 PlayerProfile 提取纹理（在线玩家 profile / 头颅 profile 通用）。 */
    public static Optional<SkinData> extractTextures(PlayerProfile profile) {
        if (profile == null) {
            return Optional.empty();
        }
        if (profile.getProperties() == null) {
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

        String value = textures.getValue();
        String ownerName = profile.getName();
        if (ownerName == null || ownerName.isBlank()) {
            ownerName = TexturesCodec.profileName(value);
        }
        UUID ownerUuid = profile.getId();
        if (ownerUuid == null) {
            ownerUuid = TexturesCodec.profileId(value);
        }
        SkinData.SkinModel model = TexturesCodec.isSlim(value) ? SkinData.SkinModel.SLIM : SkinData.SkinModel.CLASSIC;
        return Optional.of(new SkinData(ownerUuid, ownerName, value, textures.getSignature(), model));
    }
}
