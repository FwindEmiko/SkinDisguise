package top.miragedge.skindisguise.manager;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.integration.SkinsRestorerIntegration;
import top.miragedge.skindisguise.skin.SkinData;
import top.miragedge.skindisguise.skin.SkinExtractor.HeadOwner;
import top.miragedge.skindisguise.skin.SkinResolver;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 伪装状态机回归：戴/摘、快照恢复、异步皮肤恢复与迟到结果丢弃。
 *
 * 这些用例不启动服务器，使用 Mockito 模拟 Bukkit 接口；验证的是插件的
 * 状态机与 API 调用序列，不能替代真实客户端/服务端的皮肤观感验证。
 */
class DisguiseManagerTest {

    private static final UUID PLAYER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private SkinDisguise plugin;
    private Server server;
    private BukkitScheduler scheduler;
    private Player player;
    private PlayerProfile originalProfile;
    private Component originalListName;

    /** setPlayerProfile 后模拟服务端回读到的当前 profile。 */
    private final AtomicReference<PlayerProfile> currentProfile = new AtomicReference<>();
    /** 捕获 runTask：主线程回调立即执行，便于断言异步结果写回。 */
    private final List<Runnable> mainThreadTasks = new ArrayList<>();

    private DisguiseManager manager;
    private MockedStatic<SkinsRestorerIntegration> skinsRestorer;

    @BeforeEach
    void setUp() {
        plugin = mock(SkinDisguise.class);
        server = mock(Server.class);
        scheduler = mock(BukkitScheduler.class);

        when(plugin.getServer()).thenReturn(server);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("SkinDisguiseTest"));
        when(plugin.getCooldownTicks()).thenReturn(0);
        when(plugin.isChangeDisplayName()).thenReturn(true);
        when(plugin.isUpdateTabList()).thenReturn(true);
        when(plugin.isRemoteLookup()).thenReturn(true);
        when(server.getScheduler()).thenReturn(scheduler);
        when(scheduler.runTask(any(), any(Runnable.class))).thenAnswer(invocation -> {
            mainThreadTasks.add(invocation.getArgument(1));
            return mock(BukkitTask.class);
        });
        when(scheduler.runTaskLater(any(), any(Runnable.class), anyLong()))
                .thenReturn(mock(BukkitTask.class));

        player = mock(Player.class);
        originalListName = Component.text("Alice");
        when(player.getUniqueId()).thenReturn(PLAYER_ID);
        when(player.getName()).thenReturn("Alice");
        when(player.isOnline()).thenReturn(true);
        when(player.getServer()).thenReturn(server);
        when(player.playerListName()).thenReturn(originalListName);
        when(server.getPlayer(PLAYER_ID)).thenReturn(player);

        originalProfile = mock(PlayerProfile.class);
        when(originalProfile.getId()).thenReturn(PLAYER_ID);
        when(originalProfile.getName()).thenReturn("Alice");
        when(originalProfile.getProperties())
                .thenReturn(Set.of(new ProfileProperty("textures", "originalTexture", "originalSig")));
        currentProfile.set(originalProfile);
        when(player.getPlayerProfile()).thenAnswer(invocation -> currentProfile.get());
        doAnswer(invocation -> {
            currentProfile.set(invocation.getArgument(0));
            return null;
        }).when(player).setPlayerProfile(any(PlayerProfile.class));

        when(server.createProfile(any(UUID.class), anyString())).thenAnswer(invocation -> {
            PlayerProfile profile = mock(PlayerProfile.class);
            when(profile.getId()).thenReturn(invocation.getArgument(0));
            when(profile.getName()).thenReturn(invocation.getArgument(1));
            Set<ProfileProperty> properties = new LinkedHashSet<>();
            doAnswer(propertyCall -> {
                properties.add(propertyCall.getArgument(0));
                return null;
            }).when(profile).setProperty(any(ProfileProperty.class));
            when(profile.getProperties()).thenAnswer(ignored -> Set.copyOf(properties));
            return profile;
        });

        manager = new DisguiseManager(plugin);
        skinsRestorer = Mockito.mockStatic(SkinsRestorerIntegration.class);
    }

    @AfterEach
    void tearDown() {
        skinsRestorer.close();
    }

    @Test
    void equipAppliesProfileThenUnequipRestoresSnapshotAndListName() {
        skinsRestorer.when(SkinsRestorerIntegration::isAvailable).thenReturn(false);
        SkinData skin = skin("Notch", "notchTexture");

        assertEquals(DisguiseManager.ApplyResult.APPLIED, manager.applyDisguise(player, skin));
        assertTrue(manager.isDisguised(PLAYER_ID));

        PlayerProfile disguised = currentProfile.get();
        assertNotSame(originalProfile, disguised);
        verify(disguised).setProperty(new ProfileProperty("textures", "notchTexture", "sig-notchTexture"));
        verify(player).setPlayerProfile(disguised);
        // update-tab-list=true：先清空自定义 Tab 名，让 Tab 跟随 profile 名
        verify(player).playerListName((Component) null);

        assertTrue(manager.removeDisguise(player));
        assertFalse(manager.isDisguised(PLAYER_ID));
        assertSame(originalProfile, currentProfile.get());
        verify(player).setPlayerProfile(originalProfile);
        verify(player).playerListName(originalListName);
    }

    @Test
    void sameTextureIsNotAppliedTwice() {
        SkinData skin = skin("Notch", "notchTexture");
        manager.applyDisguise(player, skin);

        assertEquals(DisguiseManager.ApplyResult.UNCHANGED, manager.applyDisguise(player, skin));
        verify(player).setPlayerProfile(any(PlayerProfile.class));
    }

    @Test
    void unequipRestoresResolvedSkinAsynchronouslyWithoutBlockingMainThread() {
        skinsRestorer.when(SkinsRestorerIntegration::isAvailable).thenReturn(true);
        SkinResolver resolver = mock(SkinResolver.class);
        SkinData ownSkin = skin("Alice", "aliceTexture");
        when(resolver.resolve(any(HeadOwner.class))).thenReturn(CompletableFuture.completedFuture(ownSkin));
        when(plugin.getSkinResolver()).thenReturn(resolver);

        manager.applyDisguise(player, skin("Notch", "notchTexture"));
        manager.removeDisguise(player);

        // 主线程先贴回快照（非阻塞），异步结果尚未写回
        assertSame(originalProfile, currentProfile.get());

        // 异步结果回到主线程 → 用解析到的真实皮肤覆盖
        for (Runnable task : new ArrayList<>(mainThreadTasks)) {
            task.run();
        }
        PlayerProfile restored = currentProfile.get();
        assertNotSame(originalProfile, restored);
        verify(restored).setProperty(new ProfileProperty("textures", "aliceTexture", "sig-aliceTexture"));
        // 恢复 profile 必须保持玩家自己的名字，不能变成头颅主人的名字
        verify(server).createProfile(PLAYER_ID, "Alice");
    }

    @Test
    void lateRestoreDoesNotOverrideNewDisguise() {
        skinsRestorer.when(SkinsRestorerIntegration::isAvailable).thenReturn(true);
        SkinResolver resolver = mock(SkinResolver.class);
        CompletableFuture<SkinData> pending = new CompletableFuture<>();
        when(resolver.resolve(any(HeadOwner.class))).thenReturn(pending);
        when(plugin.getSkinResolver()).thenReturn(resolver);

        manager.applyDisguise(player, skin("Notch", "notchTexture"));
        manager.removeDisguise(player);

        // 玩家在异步恢复完成前又戴上了另一颗头颅
        manager.applyDisguise(player, skin("Herobrine", "herobrineTexture"));
        PlayerProfile disguisedAgain = currentProfile.get();

        // 迟到的恢复结果返回 → 必须被代号守卫丢弃
        pending.complete(skin("Alice", "aliceTexture"));
        for (Runnable task : new ArrayList<>(mainThreadTasks)) {
            task.run();
        }

        assertSame(disguisedAgain, currentProfile.get());
        assertTrue(manager.isDisguised(PLAYER_ID));
    }

    @Test
    void clearAllDisguisesDoesNotRequireAsyncResolver() {
        skinsRestorer.when(SkinsRestorerIntegration::isAvailable).thenReturn(true);
        when(plugin.getSkinResolver()).thenReturn(null);
        manager.applyDisguise(player, skin("Notch", "notchTexture"));

        manager.clearAllDisguises();

        assertFalse(manager.isDisguised(PLAYER_ID));
        assertSame(originalProfile, currentProfile.get());
    }

    private static SkinData skin(String name, String value) {
        return new SkinData(UUID.randomUUID(), name, value, "sig-" + value, SkinData.SkinModel.CLASSIC);
    }
}
