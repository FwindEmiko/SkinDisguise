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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
 * 伪装状态机回归：戴/摘、快照恢复、SkinsRestorer 异步恢复的延迟校验。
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
    /** 捕获 runTaskLater：延迟任务与延迟 tick。 */
    private final List<Runnable> delayedTasks = new ArrayList<>();
    private final List<Long> delayedDelays = new ArrayList<>();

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
        when(server.getScheduler()).thenReturn(scheduler);
        when(scheduler.runTaskLater(any(), any(Runnable.class), anyLong())).thenAnswer(invocation -> {
            delayedTasks.add(invocation.getArgument(1));
            delayedDelays.add(invocation.getArgument(2));
            return mock(BukkitTask.class);
        });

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
    void skinsRestorerRestoreWaitsForVerificationAndFallsBackWhenStillDisguised() {
        skinsRestorer.when(SkinsRestorerIntegration::isAvailable).thenReturn(true);
        skinsRestorer.when(() -> SkinsRestorerIntegration.restoreSkin(player)).thenReturn(true);

        manager.applyDisguise(player, skin("Notch", "notchTexture"));
        manager.removeDisguise(player);

        // SR 只是受理：立即回读仍应是伪装 profile，且尚未用快照兜底
        assertNotSame(originalProfile, currentProfile.get());
        assertEquals(1, delayedTasks.size());
        assertEquals(20L, delayedDelays.get(0));
        verify(player, never()).setPlayerProfile(originalProfile);

        // 20 tick 后 SR 仍未生效（profile 还是伪装纹理）→ 快照兜底
        delayedTasks.get(0).run();
        assertSame(originalProfile, currentProfile.get());
        verify(player).setPlayerProfile(originalProfile);
    }

    @Test
    void skinsRestorerRestoreKeepsSnapshotButDoesNotOverrideSuccessfulRestore() {
        skinsRestorer.when(SkinsRestorerIntegration::isAvailable).thenReturn(true);
        skinsRestorer.when(() -> SkinsRestorerIntegration.restoreSkin(player)).thenReturn(true);

        manager.applyDisguise(player, skin("Notch", "notchTexture"));
        manager.removeDisguise(player);

        // 模拟 SR 在这 20 tick 内已经恢复成功
        currentProfile.set(originalProfile);
        delayedTasks.get(0).run();

        verify(player, never()).setPlayerProfile(originalProfile);
        assertSame(originalProfile, currentProfile.get());
    }

    @Test
    void skinsRestorerRejectionFallsBackImmediately() {
        skinsRestorer.when(SkinsRestorerIntegration::isAvailable).thenReturn(true);
        skinsRestorer.when(() -> SkinsRestorerIntegration.restoreSkin(player)).thenReturn(false);

        manager.applyDisguise(player, skin("Notch", "notchTexture"));
        manager.removeDisguise(player);

        assertSame(originalProfile, currentProfile.get());
        assertTrue(delayedTasks.isEmpty());
    }

    @Test
    void redisguiseBeforeVerificationDoesNotRestoreStaleSnapshot() {
        skinsRestorer.when(SkinsRestorerIntegration::isAvailable).thenReturn(true);
        skinsRestorer.when(() -> SkinsRestorerIntegration.restoreSkin(player)).thenReturn(true);

        manager.applyDisguise(player, skin("Notch", "notchTexture"));
        manager.removeDisguise(player);
        manager.applyDisguise(player, skin("Herobrine", "herobrineTexture"));

        delayedTasks.get(0).run();

        // 已重新伪装：延迟校验必须放弃快照恢复
        assertTrue(manager.isDisguised(PLAYER_ID));
        verify(player, never()).setPlayerProfile(originalProfile);
    }

    private static SkinData skin(String name, String value) {
        return new SkinData(UUID.randomUUID(), name, value, "sig-" + value, SkinData.SkinModel.CLASSIC);
    }
}
