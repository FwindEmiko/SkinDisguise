package top.miragedge.skindisguise.util;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class UuidUtilTest {

    @Test
    void parsesDashedUuid() {
        UUID uuid = UuidUtil.fromStringLenient("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        assertEquals("069a79f4-44e9-4726-a5be-fca90e38aaf5", uuid.toString());
    }

    @Test
    void parsesPlainMojangUuid() {
        UUID uuid = UuidUtil.fromStringLenient("069a79f444e94726a5befca90e38aaf5");
        assertEquals("069a79f4-44e9-4726-a5be-fca90e38aaf5", uuid.toString());
    }

    @Test
    void normalizeAddsDashes() {
        assertEquals("069a79f4-44e9-4726-a5be-fca90e38aaf5",
                UuidUtil.normalize("069a79f444e94726a5befca90e38aaf5"));
    }

    @Test
    void rejectsInvalid() {
        assertNull(UuidUtil.fromStringLenient("not-a-uuid"));
        assertNull(UuidUtil.fromStringLenient(""));
        assertNull(UuidUtil.fromStringLenient(null));
    }
}
