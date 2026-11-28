package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.SplashPotion;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Wolf;
import org.bukkit.entity.Zombie;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** The one attacker rule Vanish's Combat gate and Bounty attribution share. */
class PlayerAttackersTest {
    private final Player player = mock(Player.class);

    @Test
    void aPlayerIsTheirOwnDirectAttacker() {
        var attacker = PlayerAttackers.resolve(player).orElseThrow();
        assertSame(player, attacker.player());
        assertEquals(PlayerAttackers.Kind.DIRECT, attacker.kind());
    }

    @Test
    void projectilesAndThrownPotionsResolveToTheirShooter() {
        Arrow arrow = mock(Arrow.class);
        when(arrow.getShooter()).thenReturn(player);
        SplashPotion potion = mock(SplashPotion.class);
        when(potion.getShooter()).thenReturn(player);

        assertEquals(PlayerAttackers.Kind.PROJECTILE, PlayerAttackers.resolve(arrow).orElseThrow().kind());
        assertSame(player, PlayerAttackers.player(potion));
    }

    @Test
    void tntCloudsAndTamedPetsAreIndirect() {
        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getSource()).thenReturn(player);
        AreaEffectCloud cloud = mock(AreaEffectCloud.class);
        when(cloud.getSource()).thenReturn(player);
        Wolf wolf = mock(Wolf.class);
        when(wolf.getOwner()).thenReturn(player);

        for (var damager : new org.bukkit.entity.Entity[] {tnt, cloud, wolf}) {
            var attacker = PlayerAttackers.resolve(damager).orElseThrow();
            assertSame(player, attacker.player());
            assertEquals(PlayerAttackers.Kind.INDIRECT, attacker.kind());
        }
    }

    @Test
    void nonPlayerSourcesResolveToNobody() {
        Arrow skeletonArrow = mock(Arrow.class);
        when(skeletonArrow.getShooter()).thenReturn(mock(Skeleton.class));
        TNTPrimed dispenserTnt = mock(TNTPrimed.class);
        Wolf wildWolf = mock(Wolf.class);

        assertTrue(PlayerAttackers.resolve(mock(Zombie.class)).isEmpty());
        assertTrue(PlayerAttackers.resolve(skeletonArrow).isEmpty());
        assertTrue(PlayerAttackers.resolve(dispenserTnt).isEmpty());
        assertTrue(PlayerAttackers.resolve(wildWolf).isEmpty());
        assertNull(PlayerAttackers.player(null));
    }
}
