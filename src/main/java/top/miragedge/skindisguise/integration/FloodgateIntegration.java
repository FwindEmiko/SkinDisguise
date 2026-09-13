package top.miragedge.skindisguise.integration;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Floodgate（基岩版互通）集成层。
 *
 * 通过反射调用 Floodgate API，保持零硬依赖：
 * - 识别基岩版玩家 / UUID；
 * - 解析基岩版玩家真实名称（Gamertag / 去前缀名），供管理命令使用；
 * - 基岩版 UUID 不是 Mojang UUID，远程查询必须避开 Mojang 链路。
 *
 * 线程模型：refresh() 在主线程调用；其余方法只做 volatile/反射只读。
 */
public final class FloodgateIntegration {

    private static final Object LOCK = new Object();
    private static volatile boolean available = false;
    private static volatile Object api;
    private static volatile Method isFloodgatePlayerMethod;
    private static volatile Method isFloodgateIdMethod;
    private static volatile Method getPlayerMethod;
    private static volatile Method getCorrectUsernameMethod;
    private static volatile Method getUsernameMethod;
    private static volatile Method getJavaUsernameMethod;

    private FloodgateIntegration() {
    }

    /** 在主线程探测 Floodgate 可用性（onEnable / reload 时调用）。 */
    public static void refresh() {
        synchronized (LOCK) {
            available = false;
            api = null;
            isFloodgatePlayerMethod = null;
            isFloodgateIdMethod = null;
            getPlayerMethod = null;
            getCorrectUsernameMethod = null;
            getUsernameMethod = null;
            getJavaUsernameMethod = null;
            try {
                Class<?> apiClass = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
                Method getInstance = apiClass.getMethod("getInstance");
                Object instance = getInstance.invoke(null);
                if (instance == null) {
                    return;
                }
                api = instance;
                isFloodgatePlayerMethod = apiClass.getMethod("isFloodgatePlayer", UUID.class);
                isFloodgateIdMethod = apiClass.getMethod("isFloodgateId", UUID.class);
                getPlayerMethod = apiClass.getMethod("getPlayer", UUID.class);
                Class<?> playerClass = Class.forName("org.geysermc.floodgate.api.player.FloodgatePlayer");
                getCorrectUsernameMethod = playerClass.getMethod("getCorrectUsername");
                getUsernameMethod = playerClass.getMethod("getUsername");
                getJavaUsernameMethod = playerClass.getMethod("getJavaUsername");
                available = true;
            } catch (Throwable ignored) {
                available = false;
            }
        }
    }

    public static boolean isAvailable() {
        return available;
    }

    /** 是否为基岩版（Floodgate）UUID。 */
    public static boolean isBedrockUuid(UUID uuid) {
        if (!available || uuid == null) {
            return false;
        }
        try {
            if (isFloodgateIdMethod != null) {
                return Boolean.TRUE.equals(isFloodgateIdMethod.invoke(api, uuid));
            }
            if (isFloodgatePlayerMethod != null) {
                return Boolean.TRUE.equals(isFloodgatePlayerMethod.invoke(api, uuid));
            }
        } catch (Throwable ignored) {
            // 反射失败视为非基岩版
        }
        return false;
    }

    public static boolean isBedrockPlayer(Player player) {
        return player != null && isBedrockUuid(player.getUniqueId());
    }

    /** 返回基岩版玩家去前缀后的正确名称（Gamertag）；不可用时返回 null。 */
    public static String getCorrectUsername(UUID uuid) {
        if (!available || uuid == null) {
            return null;
        }
        try {
            Object floodgatePlayer = getPlayerMethod.invoke(api, uuid);
            if (floodgatePlayer == null) {
                return null;
            }
            return (String) getCorrectUsernameMethod.invoke(floodgatePlayer);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 返回基岩版玩家带 Spring 前缀的 Java 名。 */
    public static String getJavaUsername(UUID uuid) {
        if (!available || uuid == null) {
            return null;
        }
        try {
            Object floodgatePlayer = getPlayerMethod.invoke(api, uuid);
            if (floodgatePlayer == null) {
                return null;
            }
            return (String) getJavaUsernameMethod.invoke(floodgatePlayer);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 用名称解析在线玩家：先精确匹配 Bukkit 名，再匹配基岩版 Gamertag/去前缀名。 */
    public static Player resolvePlayer(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        Player exact = Bukkit.getPlayerExact(input);
        if (exact != null) {
            return exact;
        }
        if (!available) {
            return null;
        }
        String normalized = input.trim();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!isBedrockPlayer(player)) {
                continue;
            }
            String correct = getCorrectUsername(player.getUniqueId());
            String javaName = getJavaUsername(player.getUniqueId());
            if ((correct != null && normalized.equalsIgnoreCase(correct))
                    || (javaName != null && normalized.equalsIgnoreCase(javaName))) {
                return player;
            }
        }
        return null;
    }
}
