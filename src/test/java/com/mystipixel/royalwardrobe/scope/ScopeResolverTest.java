package com.mystipixel.royalwardrobe.scope;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScopeResolverTest {

    @Test
    void theExpansionIsTheTextBeforeTheFirstUnderscore() {
        assertEquals("royalskyblock", ScopeResolver.expansionOf("%royalskyblock_profile_id%"));
        assertEquals("myprofiles", ScopeResolver.expansionOf("%MyProfiles_current%"));
    }

    @Test
    void anythingThatIsNotAPlaceholderHasNoExpansion() {
        assertNull(ScopeResolver.expansionOf(""));
        assertNull(ScopeResolver.expansionOf("royalskyblock_profile_id"));
        assertNull(ScopeResolver.expansionOf("%_profile%"));
        assertNull(ScopeResolver.expansionOf("%noseparator%"));
        assertNull(ScopeResolver.expansionOf(null));
    }

    @Test
    void perProfileModeSticksOnceTheExpansionHasBeenSeen() {
        assertFalse(ScopeResolver.perProfile(false, false), "never seen: per-player");
        assertTrue(ScopeResolver.perProfile(true, false));
        assertTrue(ScopeResolver.perProfile(false, true),
                "an expansion unregistered at runtime must not fall back to the shared wardrobe");
    }

    private static final Logger LOG = Logger.getLogger("scope-test");
    private static final String SETTING = "%royalskyblock_profile_id%";

    @TempDir
    Path dir;

    private static final class FakeSkyblock implements ScopeResolver.Profiles {
        boolean running = true;
        final Map<UUID, UUID> active = new HashMap<>();

        @Override
        public boolean running() {
            return running;
        }

        @Override
        public UUID active(UUID player) {
            return active.get(player);
        }
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        return player;
    }

    private ScopeLatch latch() {
        return new ScopeLatch(dir.resolve("per-profile-scope.txt"), LOG);
    }

    @Test
    void withRoyalSkyblockTheProfileComesFromItWhateverTheSettingAndPlaceholderApi() {
        UUID id = UUID.randomUUID();
        UUID profile = UUID.randomUUID();
        for (String setting : new String[] {SETTING, "", "   ", null}) {
            for (boolean papi : new boolean[] {false, true}) {
                FakeSkyblock skyblock = new FakeSkyblock();
                skyblock.active.put(id, profile);
                Logger logger = mock(Logger.class);
                ScopeResolver resolver = new ScopeResolver(setting, null, null, logger, papi, skyblock);
                assertTrue(resolver.perProfile(), setting + "/" + papi);
                assertTrue(resolver.usesRoyalSkyblockIds(), "co-op and deletion events apply");
                assertEquals(profile.toString(), resolver.scopeFor(player(id)));
                assertNull(resolver.scopeFor(player(UUID.randomUUID())), "no profile loaded: closed");
                assertFalse(resolver.waitingForProfiles());

                new ScopeResolver(setting, resolver, null, logger, papi, skyblock).perProfile();
                verify(logger, times(SETTING.equals(setting) ? 0 : 1)).warning(anyString());
            }
        }
    }

    @Test
    void withoutRoyalSkyblockEachPlayerHasOneWardrobe() {
        FakeSkyblock skyblock = new FakeSkyblock();
        skyblock.running = false;
        for (String setting : new String[] {SETTING, ""}) {
            ScopeResolver resolver = new ScopeResolver(setting, null, latch(), LOG, false, skyblock);
            assertFalse(resolver.perProfile());
            assertEquals(ScopeResolver.GLOBAL, resolver.scopeFor(player(UUID.randomUUID())));
        }
        assertFalse(Files.exists(dir.resolve("per-profile-scope.txt")));
    }

    @Test
    void royalSkyblockGoingAwayClosesWardrobesAcrossAReload() {
        UUID id = UUID.randomUUID();
        FakeSkyblock skyblock = new FakeSkyblock();
        skyblock.active.put(id, UUID.randomUUID());
        ScopeResolver resolver = new ScopeResolver("", null, latch(), LOG, false, skyblock);
        resolver.scopeFor(player(id));
        skyblock.running = false;
        assertNull(resolver.scopeFor(player(id)), "never the shared wardrobe");
        assertTrue(resolver.waitingForProfiles());
        ScopeResolver reloaded = new ScopeResolver("", resolver, latch(), LOG, false, skyblock);
        assertTrue(reloaded.perProfile());
        assertNull(reloaded.scopeFor(player(id)));
    }

    @Test
    void aStartWithoutRoyalSkyblockStaysClosedUntilTheSettingIsBlanked() {
        FakeSkyblock missing = new FakeSkyblock();
        missing.running = false;
        for (String setting : new String[] {SETTING, "%RoyalSkyblock_profile_id%"}) {
            new ScopeResolver(setting, null, latch(), LOG, false, new FakeSkyblock()).perProfile();

            ScopeResolver next = new ScopeResolver(setting, null, latch(), LOG, false, missing);
            assertNull(next.scopeFor(player(UUID.randomUUID())), setting);
            assertTrue(next.waitingForProfiles());
            ScopeResolver blanked = new ScopeResolver("", next, latch(), LOG, false, missing);
            assertEquals(ScopeResolver.GLOBAL, blanked.scopeFor(player(UUID.randomUUID())));
        }
    }

    @Test
    void anyOtherPlaceholderIsNotUsedWhileRoyalSkyblockRuns() {
        UUID id = UUID.randomUUID();
        UUID profile = UUID.randomUUID();
        FakeSkyblock skyblock = new FakeSkyblock();
        skyblock.active.put(id, profile);
        String other = "%player_name%";
        latch().remember(other);                     // also when wardrobes were kept by it before
        for (boolean papi : new boolean[] {false, true}) {
            Logger logger = mock(Logger.class);
            ScopeResolver resolver = new ScopeResolver(other, null, latch(), logger, papi, skyblock);
            assertEquals(profile.toString(), resolver.scopeFor(player(id)));
            assertTrue(resolver.usesRoyalSkyblockIds());
            verify(logger, times(1)).warning(contains("not used"));
        }

        FakeSkyblock absent = new FakeSkyblock();
        absent.running = false;
        ScopeResolver without = new ScopeResolver(other, null, latch(), LOG, false, absent);
        assertFalse(without.usesRoyalSkyblockIds());
        assertNull(without.scopeFor(player(id)), "without RoyalSkyblock it waits for its own plugin, as before");
    }
}
