package top.miragedge.skindisguise.skin;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import org.junit.jupiter.api.Test;
import top.miragedge.skindisguise.skin.SkinExtractor.RawTextures;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 主线程/异步线程的职责切分：
 * rawTextures 只拷贝字符串（可在主线程），decode 才解析 base64/JSON（必须异步）。
 */
class SkinExtractorTest {

    private static final UUID OWNER = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    @Test
    void rawTexturesOnlyCopiesStringsWithoutDecoding() {
        String value = TexturesCodec.buildValue(OWNER, "Notch", "https://example.invalid/skin.png", true);
        PlayerProfile profile = mock(PlayerProfile.class);
        when(profile.getId()).thenReturn(OWNER);
        when(profile.getName()).thenReturn("Notch");
        when(profile.getProperties())
                .thenReturn(Set.of(new ProfileProperty("textures", value, "sig-value")));

        Optional<RawTextures> raw = SkinExtractor.rawTextures(profile);

        assertTrue(raw.isPresent());
        assertEquals(value, raw.get().value());
        assertEquals("sig-value", raw.get().signature());
        assertEquals(OWNER, raw.get().ownerUuid());
        assertEquals("Notch", raw.get().ownerName());
    }

    @Test
    void decodeTurnsRawIntoSkinData() {
        String value = TexturesCodec.buildValue(OWNER, "Notch", "https://example.invalid/skin.png", true);
        RawTextures raw = new RawTextures(value, "sig-value", OWNER, "Notch");

        SkinData skin = SkinExtractor.decode(raw);

        assertEquals(OWNER, skin.ownerUuid());
        assertEquals("Notch", skin.ownerName());
        assertEquals(value, skin.value());
        assertEquals("sig-value", skin.signature());
        assertEquals(SkinData.SkinModel.SLIM, skin.model());
    }

    @Test
    void profileWithoutTexturesYieldsEmptyRaw() {
        PlayerProfile profile = mock(PlayerProfile.class);
        when(profile.getProperties()).thenReturn(Set.of());

        assertTrue(SkinExtractor.rawTextures(profile).isEmpty());
    }
}
