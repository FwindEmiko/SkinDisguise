package top.miragedge.skindisguise.util;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import top.miragedge.skindisguise.SkinDisguise;
import top.miragedge.skindisguise.manager.DisguiseManager;
import top.miragedge.skindisguise.skin.SkinData;
import top.miragedge.skindisguise.skin.SkinExtractor.HeadOwner;
import top.miragedge.skindisguise.skin.SkinExtractor.RawTextures;
import top.miragedge.skindisguise.skin.SkinResolver;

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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 头盔状态机回归：戴上/摘下、快速换戴时“迟到的异步查询结果”不得覆盖新头盔。
 *
 * 使用假的调度器在调用线程立即执行任务，模拟主线程 tick；不启动真实服务器。
 */
class HelmetStateCheckerTest {

    private static final UUID PLAYER_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID OWNER_A = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID OWNER_B = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    private SkinDisguise plugin;
    private SkinResolver resolver;
    private HelmetStateChecker checker;
    private DisguiseManager manager;
    private Player player;
    private PlayerInventory inventory;
    private PlayerProfile originalProfile;
    private final AtomicReference<PlayerProfile> currentProfile = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        plugin = mock(SkinDisguise.class);
        Server server = mock(Server.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        resolver = mock(SkinResolver.class);
        inventory = mock(PlayerInventory.class);
        manager = new DisguiseManager(plugin);

        // 带纹理的头颅走异步解码快路径：这里直接返回解析结果（等价于 decode）
        when(resolver.resolve(any(RawTextures.class))).thenAnswer(invocation -> {
            RawTextures raw = invocation.getArgument(0);
            return CompletableFuture.completedFuture(new SkinData(
                    raw.ownerUuid(), raw.ownerName(), raw.value(), raw.signature(),
                    SkinData.SkinModel.CLASSIC));
        });
        // 两参重载：有在线 profile 快照走快路径，否则走网络解析（由各用例单独 stub）
        when(resolver.resolve(any(HeadOwner.class), any())).thenAnswer(invocation -> {
            RawTextures hint = invocation.getArgument(1);
            if (hint != null) {
                return resolver.resolve(hint);
            }
            return resolver.resolve((HeadOwner) invocation.getArgument(0));
        });

        when(plugin.getServer()).thenReturn(server);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("SkinDisguiseTest"));
        when(plugin.getCooldownTicks()).thenReturn(0);
        when(plugin.isChangeDisplayName()).thenReturn(true);
        when(plugin.isUpdateTabList()).thenReturn(true);
        when(plugin.isRemoteLookup()).thenReturn(true);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getDisguiseManager()).thenReturn(manager);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getPlayer(PLAYER_ID)).thenAnswer(invocation -> player);

        // 立即执行同步任务，模拟下一 tick；延迟任务记录但不自动执行
        when(scheduler.runTask(any(), any(Runnable.class))).thenAnswer(invocation -> {
            ((Runnable) invocation.getArgument(1)).run();
            return mock(BukkitTask.class);
        });
        when(scheduler.runTaskLater(any(), any(Runnable.class), anyLong())).thenAnswer(invocation -> mock(BukkitTask.class));

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(PLAYER_ID);
        when(player.getName()).thenReturn("Me");
        when(player.isOnline()).thenReturn(true);
        when(player.getServer()).thenReturn(server);
        when(player.hasPermission(anyString())).thenReturn(true);
        when(player.getInventory()).thenReturn(inventory);
        when(player.playerListName()).thenReturn(Component.text("Me"));

        originalProfile = mock(PlayerProfile.class);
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
            Set<ProfileProperty> properties = new java.util.LinkedHashSet<>();
            doAnswer(propertyCall -> {
                properties.add(propertyCall.getArgument(0));
                return null;
            }).when(profile).setProperty(any(ProfileProperty.class));
            when(profile.getProperties()).thenAnswer(ignored -> Set.copyOf(properties));
            return profile;
        });

        checker = new HelmetStateChecker(plugin, resolver);
    }

    @Test
    void equipAppliesDisguiseAndUnequipRestoresOriginalProfile() {
        ItemStack head = head("Alice", OWNER_A, "aliceTexture");
        when(inventory.getHelmet()).thenReturn(head);

        checker.checkNow(player);

        assertTrue(manager.isDisguised(PLAYER_ID));
        assertEquals("Alice", manager.getDisguisedTargetName(PLAYER_ID));
        verify(plugin.getServer()).createProfile(eq(PLAYER_ID), eq("Alice"));
        PlayerProfile disguised = currentProfile.get();
        assertNotSame(originalProfile, disguised);

        when(inventory.getHelmet()).thenReturn(null);
        checker.checkNow(player);

        assertFalse(manager.isDisguised(PLAYER_ID));
        assertSame(originalProfile, currentProfile.get());
        verify(player).setPlayerProfile(originalProfile);
    }

    @Test
    void delayedLookupForOldHeadCannotOverrideNewHead() {
        CompletableFuture<SkinData> pendingA = new CompletableFuture<>();
        when(resolver.resolve(any(HeadOwner.class))).thenReturn(pendingA);

        // 戴上无纹理头颅 A → 异步查询挂起
        ItemStack headA = head("Alice", OWNER_A, null);
        when(inventory.getHelmet()).thenReturn(headA);
        checker.checkNow(player);
        assertFalse(manager.isDisguised(PLAYER_ID));

        // 查询完成前换成带纹理头颅 B → 立即应用 B
        ItemStack headB = head("Bob", OWNER_B, "bobTexture");
        when(inventory.getHelmet()).thenReturn(headB);
        checker.checkNow(player);
        assertTrue(manager.isDisguised(PLAYER_ID));
        assertEquals("Bob", manager.getDisguisedTargetName(PLAYER_ID));
        PlayerProfile afterB = currentProfile.get();

        // A 的查询迟到：必须丢弃，不得把玩家改成 A
        pendingA.complete(new SkinData(OWNER_A, "Alice", "aliceTexture", "aliceSig", SkinData.SkinModel.CLASSIC));

        verify(plugin.getServer(), never()).createProfile(any(UUID.class), eq("Alice"));
        assertEquals("Bob", manager.getDisguisedTargetName(PLAYER_ID));
        assertSame(afterB, currentProfile.get());
    }

    @Test
    void switchingToUntexturedHeadClearsStaleAutoDisguise() {
        ItemStack headA = head("Alice", OWNER_A, "aliceTexture");
        when(inventory.getHelmet()).thenReturn(headA);
        checker.checkNow(player);
        assertTrue(manager.isDisguised(PLAYER_ID));

        // 换成另一个无纹理头颅且查询挂起：旧自动伪装必须立刻清除，避免皮肤与头盔不一致
        CompletableFuture<SkinData> pendingB = new CompletableFuture<>();
        when(resolver.resolve(any(HeadOwner.class))).thenReturn(pendingB);
        ItemStack headB = head("Bob", OWNER_B, null);
        when(inventory.getHelmet()).thenReturn(headB);
        checker.checkNow(player);

        assertFalse(manager.isDisguised(PLAYER_ID));
        assertSame(originalProfile, currentProfile.get());
    }

    private static ItemStack head(String ownerName, UUID ownerId, String textureValue) {
        ItemStack item = mock(ItemStack.class);
        when(item.getType()).thenReturn(Material.PLAYER_HEAD);
        SkullMeta meta = mock(SkullMeta.class);
        PlayerProfile profile = mock(PlayerProfile.class);
        when(profile.getId()).thenReturn(ownerId);
        when(profile.getName()).thenReturn(ownerName);
        when(profile.getProperties()).thenReturn(textureValue == null
                ? Set.of()
                : Set.of(new ProfileProperty("textures", textureValue, "sig-" + textureValue)));
        when(meta.getPlayerProfile()).thenReturn(profile);
        when(item.getItemMeta()).thenReturn(meta);
        return item;
    }
}
