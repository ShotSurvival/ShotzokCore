package com.shotzok.settings;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.bukkit.entity.Mob;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Slime;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.junit.jupiter.api.Test;

class SettingsListenerMobDamageTest {
    @Test
    void namedMobsCannotRetainTheirTargetOrDealContactDamage() {
        for (Class<? extends Mob> type : java.util.List.of(org.bukkit.entity.Zombie.class,
                org.bukkit.entity.Skeleton.class, org.bukkit.entity.Vindicator.class, org.bukkit.entity.Enderman.class)) {
            Fixture fixture = fixture(settings(false, true));
            Mob mob = mock(type);
            when(mob.customName()).thenReturn(net.kyori.adventure.text.Component.text("Johnny"));
            when(mob.getTarget()).thenReturn(fixture.player());
            var pathfinder = mock(com.destroystokyo.paper.entity.Pathfinder.class);
            when(mob.getPathfinder()).thenReturn(pathfinder);
            var target = mock(org.bukkit.event.entity.EntityTargetLivingEntityEvent.class);
            when(target.getEntity()).thenReturn(mob); when(target.getTarget()).thenReturn(fixture.player());
            fixture.listener().onMobTarget(target);
            verify(target).setCancelled(true); verify(mob).setTarget(null); verify(pathfinder).stopPathfinding();
            var hit = damageEvent(fixture.player(), mob);
            fixture.listener().onMobDamage(hit);
            verify(hit).setCancelled(true);
        }
    }

    @Test
    void indirectDamageUsesTheCausingMobEvenWhenTheDamagerIsNotAMobOrProjectile() {
        Fixture fixture = fixture(settings(false, true));
        var fangs = mock(org.bukkit.entity.EvokerFangs.class);
        var source = mock(org.bukkit.damage.DamageSource.class);
        when(source.getCausingEntity()).thenReturn(mock(org.bukkit.entity.Evoker.class));
        var event = damageEvent(fixture.player(), fangs);
        when(event.getDamageSource()).thenReturn(source);
        fixture.listener().onMobDamage(event);
        verify(event).setCancelled(true);
    }

    @Test
    void genericMobAttributedDamageIsBlockedButEnvironmentalAndPlayerDamageAreNot() {
        Fixture fixture = fixture(settings(false, true));
        var source = mock(org.bukkit.damage.DamageSource.class);
        var event = mock(org.bukkit.event.entity.EntityDamageEvent.class);
        when(event.getEntity()).thenReturn(fixture.player()); when(event.getDamageSource()).thenReturn(source);
        when(source.getCausingEntity()).thenReturn(mock(Mob.class));
        fixture.listener().onMobDamage(event);
        verify(event).setCancelled(true);
        org.mockito.Mockito.clearInvocations(event);
        when(source.getCausingEntity()).thenReturn(null);
        fixture.listener().onMobDamage(event);
        verify(event, never()).setCancelled(true);
        when(source.getCausingEntity()).thenReturn(mock(Player.class));
        when(source.getDirectEntity()).thenReturn(mock(Mob.class));
        fixture.listener().onMobDamage(event);
        verify(event, never()).setCancelled(true);
    }

    @Test
    void blocksSlimeContactDamageWhenMobTargetingIsDisabled() {
        Fixture fixture = fixture(settings(false, true));
        EntityDamageByEntityEvent event = damageEvent(fixture.player(), mock(Slime.class));

        fixture.listener().onMobDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void blocksProjectilesShotByMobsWhenMobTargetingIsDisabled() {
        Fixture fixture = fixture(settings(false, true));
        Projectile projectile = mock(Projectile.class);
        when(projectile.getShooter()).thenReturn(mock(Mob.class));
        EntityDamageByEntityEvent event = damageEvent(fixture.player(), projectile);

        fixture.listener().onMobDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void blocksPhantomDamageWhenOnlyPhantomTargetingIsDisabled() {
        Fixture fixture = fixture(settings(true, false));
        EntityDamageByEntityEvent event = damageEvent(fixture.player(), mock(Phantom.class));

        fixture.listener().onMobDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void allowsPlayerDamageWhenMobTargetingIsDisabled() {
        Fixture fixture = fixture(settings(false, true));
        EntityDamageByEntityEvent event = damageEvent(fixture.player(), mock(Player.class));

        fixture.listener().onMobDamage(event);

        verify(event, never()).setCancelled(true);
    }

    @Test
    void allowsMobDamageWhenMobTargetingIsEnabled() {
        Fixture fixture = fixture(settings(true, true));
        EntityDamageByEntityEvent event = damageEvent(fixture.player(), mock(Slime.class));

        fixture.listener().onMobDamage(event);

        verify(event, never()).setCancelled(true);
    }

    private EntityDamageByEntityEvent damageEvent(Player target, org.bukkit.entity.Entity attacker) {
        EntityDamageByEntityEvent event = mock(EntityDamageByEntityEvent.class);
        when(event.getEntity()).thenReturn(target);
        when(event.getDamager()).thenReturn(attacker);
        return event;
    }

    private Fixture fixture(PlayerSettings settings) {
        Player player = mock(Player.class);
        SettingsService service = mock(SettingsService.class);
        when(service.get(player)).thenReturn(settings);
        SettingsListener listener = new SettingsListener(
                mock(ShotzokSettingsPlugin.class),
                service,
                mock(SettingsController.class));
        return new Fixture(listener, player);
    }

    private PlayerSettings settings(boolean mobTargeting, boolean phantomTargeting) {
        return new PlayerSettings(
                true, true, true, true, true,
                true, true, true, true, true,
                true, false, true, true,
                mobTargeting, phantomTargeting,
                false, false, false,
                true, true, true, true);
    }

    private record Fixture(SettingsListener listener, Player player) {
    }
}
