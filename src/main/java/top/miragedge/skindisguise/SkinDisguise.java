package top.miragedge.skindisguise;

import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.java.JavaPlugin;
import top.miragedge.skindisguise.cache.SkinCache;
import top.miragedge.skindisguise.command.SkinDisguiseCommand;
import top.miragedge.skindisguise.integration.FloodgateIntegration;
import top.miragedge.skindisguise.integration.SkinsRestorerEventListener;
import top.miragedge.skindisguise.integration.SkinsRestorerIntegration;
import top.miragedge.skindisguise.listener.ArmorChangeListener;
import top.miragedge.skindisguise.listener.BlockDispenseListener;
import top.miragedge.skindisguise.listener.InventoryHelmetListener;
import top.miragedge.skindisguise.listener.ItemBreakListener;
import top.miragedge.skindisguise.listener.PlayerQuitListener;
import top.miragedge.skindisguise.listener.SessionListener;
import top.miragedge.skindisguise.listener.SkinCommandListener;
import top.miragedge.skindisguise.manager.DisguiseManager;
import top.miragedge.skindisguise.skin.SkinResolver;
import top.miragedge.skindisguise.util.HelmetStateChecker;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * SkinDisguise 主类
 *
 * 功能：佩戴玩家头颅后，自动将佩戴者的皮肤切换为头颅所属玩家的皮肤；
 * 摘下头颅后恢复佩戴者原始皮肤。
 *
 * 技术核心：Paper 原生 PlayerProfile API（setPlayerProfile）
 * — 无需 ProtocolLib，无需 NMS，纯 Paper API 实现。
 */
public final class SkinDisguise extends JavaPlugin {

    private static SkinDisguise instance;

    private DisguiseManager disguiseManager;
    private HelmetStateChecker helmetStateChecker;
    private SkinCache skinCache;
    private SkinResolver skinResolver;

    // ── 运行时配置值（onEnable / reload 时从 config.yml 刷新） ──
    private boolean changeDisplayName = true;
    private boolean updateTabList = true;
    private int cooldownTicks = 0;
    private boolean blockSkinCommands = true;
    private Set<String> skinCommandAliases = Set.of("skin", "sr", "skinsrestorer", "setskin");
    private boolean remoteLookup = true;
    private long lookupTimeoutMs = 5000;
    private String fallbackProvider = "crafatar";
    private int skinCacheSize = 500;
    private long skinCacheExpireHours = 4;
    private long negativeCacheMinutes = 10;
    private int maxConcurrentLookups = 4;

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        loadConfiguration();
        SkinsRestorerIntegration.refreshAvailability();
        FloodgateIntegration.refresh();

        disguiseManager = new DisguiseManager(this);
        skinCache = new SkinCache(this);
        skinResolver = new SkinResolver(this);
        helmetStateChecker = new HelmetStateChecker(this, skinResolver);

        // 监听器：覆盖右键装备、物品栏操作、发射器、耐久耗尽、死亡重生、退出、皮肤命令拦截
        getServer().getPluginManager().registerEvents(new ArmorChangeListener(helmetStateChecker), this);
        getServer().getPluginManager().registerEvents(new InventoryHelmetListener(helmetStateChecker), this);
        getServer().getPluginManager().registerEvents(new BlockDispenseListener(helmetStateChecker), this);
        getServer().getPluginManager().registerEvents(new ItemBreakListener(helmetStateChecker), this);
        getServer().getPluginManager().registerEvents(new SessionListener(helmetStateChecker), this);
        getServer().getPluginManager().registerEvents(new PlayerQuitListener(this, helmetStateChecker), this);
        getServer().getPluginManager().registerEvents(new SkinCommandListener(this), this);
        getServer().getPluginManager().registerEvents(new SkinsRestorerLifecycleListener(), this);

        // 管理命令
        PluginCommand command = getCommand("skindisguise");
        if (command != null) {
            SkinDisguiseCommand executor = new SkinDisguiseCommand(this, skinResolver);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }

        // SkinsRestorer 事件集成（防御 SR 皮肤刷新覆盖伪装）
        SkinsRestorerEventListener.register(this);

        getLogger().info("SkinDisguise 已启用 — 戴上头颅，变成他的模样。");
    }

    @Override
    public void onDisable() {
        if (disguiseManager != null) {
            disguiseManager.clearAllDisguises();
        }
        if (skinCache != null) {
            skinCache.clearInFlight();
        }
        SkinsRestorerIntegration.refreshAvailability();
        getLogger().info("SkinDisguise 已禁用 — 所有伪装已清除。");
    }

    /** /skindisguise reload 入口 */
    public void reloadPlugin() {
        reloadConfig();
        loadConfiguration();
        SkinsRestorerIntegration.refreshAvailability();
        FloodgateIntegration.refresh();
        if (skinCache != null) {
            skinCache.rebuild();
        }
        if (skinResolver != null) {
            skinResolver.refresh();
        }
        getLogger().info("配置已重载。");
    }

    private void loadConfiguration() {
        changeDisplayName = getConfig().getBoolean("settings.change-display-name", true);
        updateTabList = getConfig().getBoolean("settings.update-tab-list", true);
        cooldownTicks = Math.max(0, getConfig().getInt("settings.disguise-cooldown-ticks", 0));
        blockSkinCommands = getConfig().getBoolean("settings.block-skin-commands", true);

        Set<String> aliases = new LinkedHashSet<>();
        for (String alias : getConfig().getStringList("settings.skin-commands")) {
            String trimmed = alias.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                aliases.add(trimmed);
            }
        }
        if (aliases.isEmpty()) {
            aliases.addAll(Set.of("skin", "sr", "skinsrestorer", "setskin"));
        }
        skinCommandAliases = aliases;

        remoteLookup = getConfig().getBoolean("texture.remote-lookup", true);
        lookupTimeoutMs = Math.max(1000, getConfig().getLong("texture.lookup-timeout-ms", 5000));
        fallbackProvider = getConfig().getString("texture.fallback-provider", "crafatar");
        if (!"crafatar".equalsIgnoreCase(fallbackProvider) && !"none".equalsIgnoreCase(fallbackProvider)) {
            getLogger().warning("texture.fallback-provider 配置值非法（" + fallbackProvider
                    + "），已回退为 crafatar。");
            fallbackProvider = "crafatar";
        }
        skinCacheSize = Math.max(1, getConfig().getInt("texture.cache-size", 500));
        skinCacheExpireHours = Math.max(1, getConfig().getLong("texture.cache-expire-hours", 4));
        negativeCacheMinutes = Math.max(1, getConfig().getLong("texture.negative-cache-minutes", 10));
        maxConcurrentLookups = Math.max(1, getConfig().getInt("texture.max-concurrent-lookups", 4));
    }

    public static SkinDisguise getInstance() {
        return instance;
    }

    public DisguiseManager getDisguiseManager() {
        return disguiseManager;
    }

    public HelmetStateChecker getHelmetStateChecker() {
        return helmetStateChecker;
    }

    public SkinCache getSkinCache() {
        return skinCache;
    }

    public SkinResolver getSkinResolver() {
        return skinResolver;
    }

    public boolean isChangeDisplayName() {
        return changeDisplayName;
    }

    public boolean isUpdateTabList() {
        return updateTabList;
    }

    public int getCooldownTicks() {
        return cooldownTicks;
    }

    public boolean isBlockSkinCommands() {
        return blockSkinCommands;
    }

    public Set<String> getSkinCommandAliases() {
        return skinCommandAliases;
    }

    public boolean isRemoteLookup() {
        return remoteLookup;
    }

    public long getLookupTimeoutMs() {
        return lookupTimeoutMs;
    }

    public String getFallbackProvider() {
        return fallbackProvider;
    }

    public int getSkinCacheSize() {
        return skinCacheSize;
    }

    public long getSkinCacheExpireHours() {
        return skinCacheExpireHours;
    }

    public long getNegativeCacheMinutes() {
        return negativeCacheMinutes;
    }

    public int getMaxConcurrentLookups() {
        return maxConcurrentLookups;
    }

    /** 监听 SkinsRestorer 的启停，动态刷新集成可用性（主线程执行）。 */
    private static final class SkinsRestorerLifecycleListener implements Listener {
        @EventHandler
        public void onPluginEnable(PluginEnableEvent event) {
            if ("SkinsRestorer".equals(event.getPlugin().getName())) {
                SkinsRestorerIntegration.refreshAvailability();
            }
        }

        @EventHandler
        public void onPluginDisable(PluginDisableEvent event) {
            if ("SkinsRestorer".equals(event.getPlugin().getName())) {
                SkinsRestorerIntegration.refreshAvailability();
            }
        }
    }
}
