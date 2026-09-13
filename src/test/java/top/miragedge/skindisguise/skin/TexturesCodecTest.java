package top.miragedge.skindisguise.skin;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TexturesCodecTest {

    @Test
    void buildValueRoundTrips() {
        UUID uuid = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        String value = TexturesCodec.buildValue(uuid, "Notch", "https://example.invalid/skin.png", true);
        assertNotNull(value);
        assertEquals(uuid, TexturesCodec.profileId(value));
        assertEquals("Notch", TexturesCodec.profileName(value));
        assertTrue(TexturesCodec.isSlim(value));
    }

    @Test
    void profileIdHandlesMojangPlainUuid() {
        // 纹理 JSON 内 profileId 也可能是 32 位无连字符格式
        String json = "{\"timestamp\":1,\"profileId\":\"069a79f444e94726a5befca90e38aaf5\","
                + "\"profileName\":\"Notch\",\"textures\":{\"SKIN\":{\"url\":\"https://example.invalid/skin.png\"}}}";
        String value = java.util.Base64.getEncoder().encodeToString(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"), TexturesCodec.profileId(value));
    }

    @Test
    void classicModelIsNotSlim() {
        String value = TexturesCodec.buildValue(UUID.randomUUID(), "Steve", "https://example.invalid/skin.png", false);
        assertFalse(TexturesCodec.isSlim(value));
    }

    @Test
    void malformedValueReturnsNull() {
        assertNull(TexturesCodec.profileId("!!!not-base64!!!"));
        assertNull(TexturesCodec.profileName("!!!not-base64!!!"));
    }
}
