package com.mystipixel.royalwardrobe.gui;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/** When a player may put on or take off a saved set: the {@code swapping} section of config.yml. Main thread. */
public final class SwapRules implements Listener {

    public static final String BYPASS = "royalwardrobe.bypass";

    enum Verdict { ALLOWED, BLOCKED_WORLD, IN_COMBAT, COOLDOWN }

    /** {@code seconds} until the swap is allowed again, rounded up; 0 when waiting doesn't help. */
    record Check(Verdict verdict, long seconds) {
    }

    private static final Check ALLOWED = new Check(Verdict.ALLOWED, 0);

    private final LongSupplier clock;            // milliseconds
    private final Map<UUID, Long> lastSwap = new HashMap<>();
    private final Map<UUID, Long> lastFight = new HashMap<>();
    private long cooldown;
    private long combat;
    private boolean mobsCount;
    private Set<String> blockedWorlds = Set.of();

    public SwapRules(LongSupplier clock) {
        this.clock = clock;
    }

    /** {@code section} may be null: a config from before these rules existed has none of them. */
    public void configure(ConfigurationSection section) {
        cooldown = section == null ? 0 : Math.max(0, section.getLong("cooldown-seconds", 0)) * 1000;
        combat = section == null ? 0 : Math.max(0, section.getLong("combat-seconds", 0)) * 1000;
        mobsCount = section != null && section.getBoolean("combat-with-mobs", false);
        Set<String> worlds = new HashSet<>();
        if (section != null) {
            section.getStringList("blocked-worlds").forEach(world -> worlds.add(world.toLowerCase(Locale.ROOT)));
        }
        blockedWorlds = worlds;
    }

    Check check(UUID player, String world) {
        if (blockedWorlds.contains(world.toLowerCase(Locale.ROOT))) {
            return new Check(Verdict.BLOCKED_WORLD, 0);
        }
        long fighting = left(lastFight.get(player), combat);
        if (fighting > 0) {
            return new Check(Verdict.IN_COMBAT, fighting);
        }
        long cooling = left(lastSwap.get(player), cooldown);
        return cooling > 0 ? new Check(Verdict.COOLDOWN, cooling) : ALLOWED;
    }

    private long left(Long since, long length) {
        if (since == null || length <= 0) {
            return 0;
        }
        return Math.max(0, (since + length - clock.getAsLong() + 999) / 1000);
    }

    void swapped(UUID player) {
        if (cooldown > 0) {
            lastSwap.put(player, clock.getAsLong());
        }
    }

    void fought(UUID player) {
        lastFight.put(player, clock.getAsLong());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (combat <= 0) {
            return;
        }
        Entity attacker = event.getDamager();
        if (attacker instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
            attacker = shooter;
        }
        Entity victim = event.getEntity();
        if (attacker.equals(victim)) {
            return;                              // an ender pearl or one's own arrow
        }
        boolean betweenPlayers = attacker instanceof Player && victim instanceof Player;
        if (!betweenPlayers && !(mobsCount && attacker instanceof org.bukkit.entity.LivingEntity
                && victim instanceof org.bukkit.entity.LivingEntity)) {
            return;
        }
        if (attacker instanceof Player) {
            fought(attacker.getUniqueId());
        }
        if (victim instanceof Player) {
            fought(victim.getUniqueId());
        }
    }

    // timers outlive a quit, so rejoining doesn't reset them; what has run out goes
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastSwap.values().removeIf(since -> left(since, cooldown) == 0);
        lastFight.values().removeIf(since -> left(since, combat) == 0);
    }
}
