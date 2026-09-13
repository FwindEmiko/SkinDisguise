package top.miragedge.skindisguise.util;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * UUID 字符串解析工具。
 *
 * Mojang API 返回的 id 是 32 位无连字符格式，而 Java UUID.fromString
 * 只接受 36 位带连字符格式；本工具统一做宽松解析，避免名称→UUID 链路必失败。
 */
public final class UuidUtil {

    private static final Pattern DASHED = Pattern.compile(
            "^([0-9a-fA-F]{8})-([0-9a-fA-F]{4})-([0-9a-fA-F]{4})-([0-9a-fA-F]{4})-([0-9a-fA-F]{12})$");
    private static final Pattern PLAIN = Pattern.compile(
            "^([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})$");

    private UuidUtil() {
    }

    /** 宽松解析 UUID：兼容 36 位带连字符与 32 位无连字符；非法输入返回 null。 */
    public static UUID fromStringLenient(String value) {
        if (value == null) {
            return null;
        }
        String s = value.trim();
        if (s.isEmpty()) {
            return null;
        }
        Matcher dashed = DASHED.matcher(s);
        if (dashed.matches()) {
            return UUID.fromString(s);
        }
        Matcher plain = PLAIN.matcher(s);
        if (plain.matches()) {
            return UUID.fromString(plain.group(1) + "-" + plain.group(2) + "-" + plain.group(3)
                    + "-" + plain.group(4) + "-" + plain.group(5));
        }
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    /** 把 32 位无连字符 UUID 规范化为 36 位；非法/已是 36 位则原样返回。 */
    public static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String s = value.trim();
        Matcher plain = PLAIN.matcher(s);
        if (plain.matches()) {
            return plain.group(1) + "-" + plain.group(2) + "-" + plain.group(3)
                    + "-" + plain.group(4) + "-" + plain.group(5);
        }
        return s;
    }
}
