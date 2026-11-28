package com.shotzok.vanish;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.SplashPotion;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Wolf;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Vanish persistence safety, the shared Combat rule, and the new Build/Items gates. */
class VanishModuleBehaviourTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @Test
    void disableBeforeLoadNeverOverwritesSavedState(@TempDir Path dir) throws Exception {
        Path data = seed(dir, "vanished:\n- " + UUID.randomUUID() + "\nabilities:\n  combat:\n  - "
                + UUID.randomUUID() + "\n");
        byte[] before = Files.readAllBytes(data);
        ShotzokVanishPlugin module = new ShotzokVanishPlugin(plugin(dir));

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            module.onDisable();
        }

        assertArrayEquals(before, Files.readAllBytes(data));
    }

    @Test
    void anUnreadableFileIsKeptAndNeverSavedOver(@TempDir Path dir) throws Exception {
        Path data = seed(dir, "vanished: [unclosed\n  : : :\n");
        byte[] before = Files.readAllBytes(data);
        ShotzokVanishPlugin module = new ShotzokVanishPlugin(plugin(dir));

        invoke(module, "loadData");
        invoke(module, "saveData");

        assertFalse((Boolean) get(module, "dataLoaded"));
        assertArrayEquals(before, Files.readAllBytes(data));
    }

    @Test
    void aLoadedFileRoundTrips(@TempDir Path dir) throws Exception {
        UUID staff = UUID.randomUUID();
        UUID fighter = UUID.randomUUID();
        seed(dir, "vanished:\n- " + staff + "\nabilities:\n  combat:\n  - " + fighter + "\n");
        ShotzokVanishPlugin module = new ShotzokVanishPlugin(plugin(dir));

        invoke(module, "loadData");
        invoke(module, "saveData");

        YamlConfiguration saved = YamlConfiguration.loadConfiguration(dir.resolve("data/vanish.yml").toFile());
        assertTrue(saved.getStringList("vanished").contains(staff.toString()));
        assertTrue(saved.getStringList("abilities.combat").contains(fighter.toString()));
    }

    @Test
    void combatGateBlocksTntAndPetsOfAVanishedPlayer(@TempDir Path dir) throws Exception {
        ShotzokVanishPlugin module = module(dir);
        Player staff = vanished(module, "Staff");
        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getSource()).thenReturn(staff);
        Wolf wolf = mock(Wolf.class);
        when(wolf.getOwner()).thenReturn(staff);

        for (var damager : new org.bukkit.entity.Entity[] {tnt, wolf}) {
            EntityDamageByEntityEvent event = mock(EntityDamageByEntityEvent.class);
            when(event.getDamager()).thenReturn(damager);
            when(event.getEntity()).thenReturn(mock(Player.class));
            module.onDamage(event);
            verify(event).setCancelled(true);
        }
    }

    @Test
    void combatAbilityLetsTheSameHitThrough(@TempDir Path dir) throws Exception {
        ShotzokVanishPlugin module = module(dir);
        Player staff = vanished(module, "Staff");
        when(staff.hasPermission(VanishAbility.COMBAT.permission())).thenReturn(true);
        ((VanishAbilityState) get(module, "abilities")).set(staff.getUniqueId(), VanishAbility.COMBAT, true);
        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getSource()).thenReturn(staff);
        EntityDamageByEntityEvent event = mock(EntityDamageByEntityEvent.class);
        when(event.getDamager()).thenReturn(tnt);
        when(event.getEntity()).thenReturn(mock(Player.class));

        module.onDamage(event);

        verify(event, never()).setCancelled(true);
    }

    @Test
    void splashAndLingeringPotionsSpareEveryoneButTheThrower(@TempDir Path dir) throws Exception {
        ShotzokVanishPlugin module = module(dir);
        Player staff = vanished(module, "Staff");
        LivingEntity bystander = mock(LivingEntity.class);
        when(bystander.getUniqueId()).thenReturn(UUID.randomUUID());

        SplashPotion potion = mock(SplashPotion.class);
        when(potion.getShooter()).thenReturn(staff);
        PotionSplashEvent splash = mock(PotionSplashEvent.class);
        when(splash.getPotion()).thenReturn(potion);
        when(splash.getAffectedEntities()).thenReturn(List.of(staff, bystander));
        module.onPotionSplash(splash);
        verify(splash).setIntensity(bystander, 0D);
        verify(splash, never()).setIntensity(eq(staff), anyDouble());

        AreaEffectCloud cloud = mock(AreaEffectCloud.class);
        when(cloud.getSource()).thenReturn(staff);
        AreaEffectCloudApplyEvent apply = mock(AreaEffectCloudApplyEvent.class);
        List<LivingEntity> affected = new ArrayList<>(List.of(staff, bystander));
        when(apply.getEntity()).thenReturn(cloud);
        when(apply.getAffectedEntities()).thenReturn(affected);
        module.onCloudApply(apply);
        assertTrue(affected.contains(staff));
        assertFalse(affected.contains(bystander));
    }

    @Test
    void aVanishedKillersVictimGetsNoDeathMessage(@TempDir Path dir) throws Exception {
        ShotzokVanishPlugin module = module(dir);
        Player staff = vanished(module, "Staff");
        Player victim = player("Victim");
        when(victim.getKiller()).thenReturn(null);
        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getSource()).thenReturn(staff);
        DamageSource source = mock(DamageSource.class);
        when(source.getDirectEntity()).thenReturn(tnt);
        PlayerDeathEvent event = mock(PlayerDeathEvent.class);
        when(event.getPlayer()).thenReturn(victim);
        when(event.getDamageSource()).thenReturn(source);

        module.suppressDeathMessage(event);

        verify(event).deathMessage(null);
    }

    @Test
    void anOrdinaryKillKeepsItsDeathMessage(@TempDir Path dir) throws Exception {
        ShotzokVanishPlugin module = module(dir);
        Player victim = player("Victim");
        Player killer = player("Killer");
        when(victim.getKiller()).thenReturn(killer);
        PlayerDeathEvent event = mock(PlayerDeathEvent.class);
        when(event.getPlayer()).thenReturn(victim);
        when(event.getDamageSource()).thenReturn(mock(DamageSource.class));

        module.suppressDeathMessage(event);

        verify(event, never()).deathMessage(any());
    }

    @Test
    void bucketsNeedTheBuildAbility(@TempDir Path dir) throws Exception {
        ShotzokVanishPlugin module = module(dir);
        Player staff = vanished(module, "Staff");
        PlayerBucketEmptyEvent event = mock(PlayerBucketEmptyEvent.class);
        when(event.getPlayer()).thenReturn(staff);

        module.onBucketEmpty(event);

        verify(event).setCancelled(true);
        // The code default replaces the raw key that used to be shown.
        verify(staff).sendActionBar(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
                .legacyAmpersand().deserialize(ShotzokVanishPlugin.FEEDBACK_DEFAULTS.get("place-blocked")));
    }

    @Test
    void aVisibleJoinerIsShownToEveryoneAgain(@TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = plugin(dir);
        ShotzokVanishPlugin module = new ShotzokVanishPlugin(plugin);
        set(module, "config", new YamlConfiguration());
        Player joiner = player("Joiner");
        Player viewer = player("Viewer");
        PlayerJoinEvent event = mock(PlayerJoinEvent.class);
        when(event.getPlayer()).thenReturn(joiner);

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(call -> List.of(viewer, joiner));
            module.onJoin(event);
        }

        verify(viewer).showPlayer(plugin, joiner);
        verify(joiner, never()).showPlayer(any(), eq(joiner));
    }

    @Test
    void endingVanishShowsTheTargetBecauseAntiEspCancelsTrackingInstead(@TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = plugin(dir);
        ShotzokVanishPlugin module = new ShotzokVanishPlugin(plugin);
        Player target = player("Target"), viewer = player("Viewer");
        Method restore = ShotzokVanishPlugin.class.getDeclaredMethod("restoreRuntimeState", Player.class);
        restore.setAccessible(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(ignored -> List.of(viewer, target));
            restore.invoke(module, target);
        }
        verify(viewer).showPlayer(plugin, target);
    }

    @Test
    void staffHeadFeatureNeverUnhidesTheActualVanishedPlayer(@TempDir Path dir) throws Exception {
        var module = module(dir); var target = vanished(module, "Target");
        Player viewer = player("Op"); when(viewer.isOp()).thenReturn(true);
        var tracking = mock(io.papermc.paper.event.player.PlayerTrackEntityEvent.class);
        when(tracking.getPlayer()).thenReturn(viewer); when(tracking.getEntity()).thenReturn(target);
        module.onTrack(tracking);
        verify(tracking).setCancelled(true);
    }

    @Test
    void displayFailureRemovesHeadsAndKeepsTheRealPlayerHidden(@TempDir Path dir) throws Exception {
        var module = module(dir); var target = vanished(module, "Target");
        var heads = mock(VanishHeads.class); var task = mock(org.bukkit.scheduler.BukkitTask.class);
        set(module, "heads", heads); set(module, "headTask", task);
        org.mockito.Mockito.doThrow(new IllegalStateException("display unavailable")).when(heads).refresh(any());
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(target));
            invoke(module, "refreshHeads");
        }
        verify(heads).close(); verify(task).cancel(); assertTrue(module.isVanished(target));
        assertTrue(get(module, "heads") == null);
        verify(target, never()).setGameMode(any());
    }

    private static Path seed(Path dir, String yaml) throws Exception {
        Path data = dir.resolve("data").resolve("vanish.yml");
        Files.createDirectories(data.getParent());
        Files.writeString(data, yaml, StandardCharsets.UTF_8);
        return data;
    }

    private static ShotzokVanishPlugin module(Path dir) throws Exception {
        ShotzokVanishPlugin module = new ShotzokVanishPlugin(plugin(dir));
        YamlConfiguration config = new YamlConfiguration();
        config.set("sounds.blocked.enabled", false);
        set(module, "config", config);
        return module;
    }

    @SuppressWarnings("unchecked")
    private static Player vanished(ShotzokVanishPlugin module, String name) throws Exception {
        Player player = player(name);
        ((Set<UUID>) get(module, "vanished")).add(player.getUniqueId());
        return player;
    }

    private static ShotzokCorePlugin plugin(Path dir) {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getServer()).thenReturn(mock(Server.class));
        return plugin;
    }

    private static Player player(String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString())).thenReturn(false);
        return player;
    }

    private static void invoke(Object target, String name) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(target);
    }

    private static Object get(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
}
