package top.miragedge.skindisguise.skin;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import top.miragedge.skindisguise.util.UuidUtil;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * 纹理数据编解码工具。
 *
 * textures property 的 value 是 base64 编码的 JSON，形如：
 * {"timestamp":...,"profileId":"...","profileName":"...","textures":{"SKIN":{"url":"...","metadata":{"model":"slim"}}}}
 */
public final class TexturesCodec {

    private static final Gson GSON = new Gson();

    private TexturesCodec() {
    }

    /** 解码 base64 纹理值；失败（格式错误）返回 null。 */
    public static JsonObject decode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            byte[] raw = Base64.getDecoder().decode(value);
            String json = new String(raw, StandardCharsets.UTF_8);
            return JsonParser.parseString(json).getAsJsonObject();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** 从纹理值中提取 profileName；失败返回 null。 */
    public static String profileName(String value) {
        JsonObject root = decode(value);
        if (root == null || !root.has("profileName") || root.get("profileName").isJsonNull()) {
            return null;
        }
        try {
            return root.get("profileName").getAsString();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** 从纹理值中提取 profileId；失败返回 null。 */
    public static UUID profileId(String value) {
        JsonObject root = decode(value);
        if (root == null || !root.has("profileId") || root.get("profileId").isJsonNull()) {
            return null;
        }
        try {
            return UuidUtil.fromStringLenient(root.get("profileId").getAsString());
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** 判断纹理是否为纤细手臂（Alex）模型。 */
    public static boolean isSlim(String value) {
        JsonObject root = decode(value);
        if (root == null) {
            return false;
        }
        try {
            JsonObject skin = root.getAsJsonObject("textures").getAsJsonObject("SKIN");
            JsonObject metadata = skin == null ? null : skin.getAsJsonObject("metadata");
            if (metadata != null && metadata.has("model") && !metadata.get("model").isJsonNull()) {
                return "slim".equalsIgnoreCase(metadata.get("model").getAsString());
            }
        } catch (RuntimeException ignored) {
            // 结构不完整视为经典模型
        }
        return false;
    }

    /**
     * 构造一条合成的 textures value（用于第三方皮肤服务兜底）。
     * 客户端只读取 textures.SKIN.url 下载皮肤，签名缺失不影响渲染。
     */
    public static String buildValue(UUID uuid, String name, String skinUrl, boolean slim) {
        long timestamp = System.currentTimeMillis();
        JsonObject root = new JsonObject();
        root.addProperty("timestamp", timestamp);
        root.addProperty("profileId", uuid == null ? "" : uuid.toString());
        root.addProperty("profileName", name == null ? "" : name);

        JsonObject skin = new JsonObject();
        skin.addProperty("url", skinUrl);
        if (slim) {
            JsonObject metadata = new JsonObject();
            metadata.addProperty("model", "slim");
            skin.add("metadata", metadata);
        }

        JsonObject textures = new JsonObject();
        textures.add("SKIN", skin);
        root.add("textures", textures);

        return Base64.getEncoder().encodeToString(GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
    }
}
