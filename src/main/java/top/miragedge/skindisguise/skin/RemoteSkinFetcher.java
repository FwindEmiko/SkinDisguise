package top.miragedge.skindisguise.skin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import top.miragedge.skindisguise.util.UuidUtil;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 自有 HTTP 皮肤查询（不依赖任何外部插件）。
 *
 * 查询链：
 * 1. Mojang 会话服务器（按 UUID 取 profile，含 textures + 签名）
 * 2. Mojang 名称 → UUID 接口（仅名称时先换算 UUID）
 * 3. Crafatar 皮肤服务兜底（合成无签名纹理值，发出前会做连通性校验）
 *
 * 注意：中国服务器访问 Mojang API 可能超时，因此所有瞬间失败都返回
 * TRANSIENT（不写失败缓存），只有确定“查无此人/无纹理”才返回 NOT_FOUND；
 * 调用方 SkinResolver 会据此决定是否写 negative 缓存。
 */
public final class RemoteSkinFetcher {

    private static final String PROFILE_ENDPOINT = "https://sessionserver.mojang.com/session/minecraft/profile/";
    private static final String NAME_TO_UUID_ENDPOINT = "https://api.mojang.com/users/profiles/minecraft/";
    private static final String CRAFATAR_SKIN_URL = "https://crafatar.com/skins/";

    /**
     * 查询结果：found 表示成功；notFound 表示确定不存在（可进失败缓存）；
     * transientFailure 表示瞬时故障/超时（不应长期缓存为失败）。
     */
    public record LookupResult(Optional<SkinData> skin, boolean notFound) {
        public static LookupResult found(SkinData skin) {
            return new LookupResult(Optional.of(skin), false);
        }

        public static LookupResult missing() {
            return new LookupResult(Optional.empty(), true);
        }

        public static LookupResult transientFailure() {
            return new LookupResult(Optional.empty(), false);
        }
    }

    /** HTTP 响应：status 0 表示请求未发出/异常/超时。 */
    private record JsonResponse(JsonObject json, int status) {
        boolean ok() {
            return status >= 200 && status < 300;
        }

        boolean notFound() {
            return status == 404;
        }
    }

    private final HttpClient httpClient;
    private final Duration timeout;
    private final Logger logger;

    public RemoteSkinFetcher(Duration timeout, Logger logger) {
        this.timeout = timeout;
        this.logger = logger;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /** 按 UUID 查询 Mojang profile，提取 textures。 */
    public LookupResult fetchByUuid(UUID uuid) {
        if (uuid == null) {
            return LookupResult.missing();
        }
        JsonResponse response = getJson(PROFILE_ENDPOINT + uuid + "?unsigned=false");
        if (response.notFound()) {
            return LookupResult.missing();
        }
        if (!response.ok() || response.json() == null) {
            return LookupResult.transientFailure();
        }
        JsonObject root = response.json();
        String ownerName = getString(root, "name");
        if (!(root.get("properties") instanceof com.google.gson.JsonArray array)) {
            return LookupResult.missing();
        }
        for (JsonElement element : array) {
            if (!(element instanceof JsonObject property) || !"textures".equals(getString(property, "name"))) {
                continue;
            }
            String value = getString(property, "value");
            if (value == null || value.isBlank()) {
                continue;
            }
            String signature = getString(property, "signature");
            if (ownerName == null || ownerName.isBlank()) {
                ownerName = TexturesCodec.profileName(value);
            }
            SkinData.SkinModel model = TexturesCodec.isSlim(value) ? SkinData.SkinModel.SLIM : SkinData.SkinModel.CLASSIC;
            return LookupResult.found(new SkinData(uuid, ownerName, value, signature, model));
        }
        return LookupResult.missing();
    }

    /** 按玩家名称查询皮肤（先名称 → UUID，再取 profile）。 */
    public LookupResult fetchByName(String name) {
        if (name == null || name.isBlank()) {
            return LookupResult.missing();
        }
        JsonResponse response = getJson(NAME_TO_UUID_ENDPOINT + encode(name));
        if (response.notFound()) {
            return LookupResult.missing();
        }
        if (!response.ok() || response.json() == null) {
            return LookupResult.transientFailure();
        }
        String id = getString(response.json(), "id");
        if (id == null || id.isBlank()) {
            return LookupResult.transientFailure();
        }
        UUID uuid = UuidUtil.fromStringLenient(id);
        if (uuid == null) {
            return LookupResult.transientFailure();
        }
        return fetchByUuid(uuid);
    }

    /**
     * Crafatar 兜底：先校验 Crafatar 皮肤 URL 可达（2xx 且非 404），
     * 再合成纹理值返回；校验失败返回 empty，由调用方决定是否进失败缓存。
     */
    public Optional<SkinData> fetchViaCrafatar(UUID uuid, String name) {
        if (uuid == null) {
            return Optional.empty();
        }
        String skinUrl = CRAFATAR_SKIN_URL + uuid;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(skinUrl))
                    .timeout(timeout)
                    .header("User-Agent", "SkinDisguise/1.0 (Minecraft plugin)")
                    .GET()
                    .build();
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.fine("Crafatar 兜底校验失败 HTTP " + response.statusCode() + "：" + skinUrl);
                return Optional.empty();
            }
            String value = TexturesCodec.buildValue(uuid, name, skinUrl, false);
            return Optional.of(new SkinData(uuid, name, value, null, SkinData.SkinModel.CLASSIC));
        } catch (Exception exception) {
            logger.log(Level.FINE, "Crafatar 兜底校验异常：" + skinUrl, exception);
            return Optional.empty();
        }
    }

    private JsonResponse getJson(String url) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .header("User-Agent", "SkinDisguise/1.0 (Minecraft plugin)")
                    .GET()
                    .build();
        } catch (IllegalArgumentException exception) {
            logger.log(Level.FINE, "无效的查询地址：" + url, exception);
            return new JsonResponse(null, 0);
        }
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.fine("纹理查询失败 HTTP " + response.statusCode() + "：" + url);
                return new JsonResponse(null, response.statusCode());
            }
            String body = response.body();
            if (body == null || body.isBlank()) {
                return new JsonResponse(null, response.statusCode());
            }
            JsonElement element = JsonParser.parseString(body);
            return new JsonResponse(element instanceof JsonObject object ? object : null, response.statusCode());
        } catch (Exception exception) {
            logger.log(Level.FINE, "纹理查询异常：" + url, exception);
            return new JsonResponse(null, 0);
        }
    }

    private static String getString(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return null;
        }
        try {
            return object.get(key).getAsString();
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
