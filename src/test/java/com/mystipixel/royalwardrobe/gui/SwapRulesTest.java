package com.mystipixel.royalwardrobe.gui;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SwapRulesTest {

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final SwapRules rules = new SwapRules(now::get);
    private final UUID player = UUID.randomUUID();

    @Test
    void aConfigWithoutTheSectionAllowsEverything() {
        rules.configure(null);
        rules.swapped(player);
        rules.fought(player);
        assertEquals(SwapRules.Verdict.ALLOWED, rules.check(player, "world").verdict());
    }

    @Test
    void theCooldownRunsOut() {
        configure(5, 0);
        rules.swapped(player);
        now.addAndGet(100);
        assertEquals(new SwapRules.Check(SwapRules.Verdict.COOLDOWN, 5), rules.check(player, "world"));
        assertEquals(SwapRules.Verdict.ALLOWED, rules.check(UUID.randomUUID(), "world").verdict());
        now.addAndGet(4900);
        assertEquals(SwapRules.Verdict.ALLOWED, rules.check(player, "world").verdict());
    }

    @Test
    void combatComesBeforeTheCooldown() {
        configure(60, 10);
        rules.swapped(player);
        rules.fought(player);
        assertEquals(new SwapRules.Check(SwapRules.Verdict.IN_COMBAT, 10), rules.check(player, "world"));
        now.addAndGet(10_000);
        assertEquals(new SwapRules.Check(SwapRules.Verdict.COOLDOWN, 50), rules.check(player, "world"));
    }

    @Test
    void blockedWorldsIgnoreCase() {
        configure(0, 0);
        assertEquals(SwapRules.Verdict.BLOCKED_WORLD, rules.check(player, "PvP_Arena").verdict());
        assertEquals(SwapRules.Verdict.ALLOWED, rules.check(player, "world").verdict());
    }

    private void configure(int cooldown, int combat) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("cooldown-seconds", cooldown);
        yaml.set("combat-seconds", combat);
        yaml.set("blocked-worlds", List.of("pvp_arena"));
        rules.configure(yaml);
    }
}
