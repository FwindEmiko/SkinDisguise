package top.miragedge.skindisguise.skin;

import java.util.UUID;

/**
 * 一条完整的皮肤纹理数据。
 *
 * @param ownerUuid 皮肤主人的 UUID（可能为 null，例如仅按名称查询时）
 * @param ownerName 皮肤主人的名称（可能为 null）
 * @param value     textures property 的 base64 纹理值（必填）
 * @param signature textures property 的 Mojang 签名（可为 null，合成纹理无签名）
 * @param model     皮肤模型（CLASSIC 默认 / SLIM 纤细手臂）
 */
public record SkinData(UUID ownerUuid, String ownerName, String value, String signature, SkinModel model) {

    public enum SkinModel {
        CLASSIC,
        SLIM;
    }

    public SkinData {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("纹理 value 不能为空");
        }
    }

    /**
     * 用于消息展示的名称：优先取主人名称，缺失时用泛称。
     */
    public String displayName() {
        return ownerName != null && !ownerName.isBlank() ? ownerName : "头颅主人";
    }
}
