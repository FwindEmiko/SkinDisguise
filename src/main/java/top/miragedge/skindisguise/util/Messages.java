package top.miragedge.skindisguise.util;

import org.bukkit.command.CommandSender;
import top.miragedge.skindisguise.SkinDisguise;

import java.util.Map;

/**
 * 消息工具：从 config.yml 读取模板，拼接统一前缀并替换占位符。
 * 支持占位符：{player} {target} {usage}（按 Map 传入）。
 *
 * 前缀去重：若消息模板本身已以 § 颜色/格式码开头（历史配置常见），
 * 不再重复拼接 messages.prefix，避免 `§7§o§7§o` 这类输出。
 */
public final class Messages {

    private Messages() {
    }

    public static void send(CommandSender receiver, SkinDisguise plugin, String key) {
        send(receiver, plugin, key, Map.of());
    }

    public static void send(CommandSender receiver, SkinDisguise plugin, String key, Map<String, String> placeholders) {
        if (receiver == null) {
            return;
        }
        String prefix = plugin.getConfig().getString("messages.prefix", "§7§o");
        String template = plugin.getConfig().getString("messages." + key, "");
        if (template == null || template.isEmpty()) {
            return;
        }
        String body = replacePlaceholders(template, placeholders);
        if (!body.startsWith("§")) {
            body = prefix + body;
        }
        receiver.sendMessage(body);
    }

    public static String replacePlaceholders(String template, Map<String, String> placeholders) {
        String result = template;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            result = result.replace("{" + entry.getKey() + "}", entry.getValue());
        }
        return result;
    }
}
